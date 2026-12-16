package com.yuli.yulight.editor;

import com.yuli.yulight.asset.AssetService;
import com.yuli.yulight.provider.GenerationResult;
import com.yuli.yulight.provider.ImageProvider;
import com.yuli.yulight.provider.WanRegionRequest;
import com.yuli.yulight.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.awt.image.BufferedImage;
import java.util.UUID;

/** 在原素材坐标下生成候选图。读取、生成和校验均限定在登录账号内，生成候选不会写作品版本。 */
@Service
public class RegionProcessor {
    private final AssetService assets;
    private final EditorService editor;

    RegionProcessor(AssetService assets, EditorService editor) {
        this.assets = assets;
        this.editor = editor;
    }

    /** 入队前校验目标、选区和替换素材归属。调用方须持有该修订的作品锁。 */
    public void validate(String owner, ProjectView project, RegionEdit request) {
        var layer = request.target(project.document());
        request.validate();
        if (request.cloud()) {
            var asset = assets.get(owner, layer.assetId());
            if (!WanRegionRequest.supportsSize(asset.width(), asset.height())) {
                throw RegionEdit.invalid("INVALID_REGION_SIZE", "素材尺寸不符合万相要求，请改用本地编辑");
            }
            // 入队就占用今日名额，先排除空选区、透明图层和隐藏像素。
            var source = assets.readPixels(owner, layer.assetId());
            RegionRaster.select(project.document(), layer, source, request.rect());
            if (source.getColorModel().hasAlpha()) {
                int[] row = new int[source.getWidth()];
                for (int y = 0; y < source.getHeight(); y++) {
                    source.getRGB(0, y, row.length, 1, row, 0, row.length);
                    for (int pixel : row) {
                        if ((pixel >>> 24) != 255) throw RegionEdit.invalid("TRANSPARENT_REGION", "含透明像素，请改用本地编辑");
                    }
                }
            }
        }
        if (request.replacementAssetId() != null) assets.get(owner, request.replacementAssetId());
    }

    /** 根据任务原修订重建精确选区。作品变化时返回 409，避免对新素材套用旧选区。 */
    public Prepared prepare(String owner, UUID projectId, RegionEdit request) {
        var project = editor.get(owner, projectId);
        if (project.revision() != request.baseRevision()) {
            throw new ApiException(HttpStatus.CONFLICT, "REVISION_CONFLICT", "画布版本已更新");
        }
        var layer = request.target(project.document());
        var source = assets.readPixels(owner, layer.assetId());
        var selection = RegionRaster.select(project.document(), layer, source, request.rect());
        return new Prepared(owner, request, selection, source);
    }

    /** 单次任务的不可变输入。仅持有已通过归属校验的原图与选区。 */
    public final class Prepared {
        private final String owner;
        private final RegionEdit request;
        private final RegionRaster selection;
        private final BufferedImage source;

        private Prepared(String owner, RegionEdit request, RegionRaster selection, BufferedImage source) {
            this.owner = owner;
            this.request = request;
            this.selection = selection;
            this.source = source;
        }

        /** 仅供已登记提交意图的任务使用。外发完整目标图层、像素外接框和指令。 */
        public GenerationResult submit(ImageProvider images) {
            if (!request.cloud() || !request.confirmed() || !images.supportsRegion()) {
                throw new ApiException(HttpStatus.FORBIDDEN, "REGION_DISABLED", "未允许云端重绘");
            }
            return images.submitRegion(source, selection.box(), request.instruction());
        }

        /** 仅保留候选中实际命中选区的像素。候选尺寸不匹配时拒绝合成。 */
        public BufferedImage composite(byte[] candidate) {
            return selection.composite(assets.decodeCandidate(candidate));
        }

        /** 在编辑器服务本地利用边缘填充或居中裁切已有图片，不请求外部模型。 */
        public BufferedImage local() {
            return request.replacementAssetId() == null ? selection.erase()
                    : selection.replace(assets.readPixels(owner, request.replacementAssetId()));
        }
    }

    /** 在任务完成事务内保存并回读 PNG。任何选区外像素不一致都将中止事务并回收文件。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID save(Prepared input, BufferedImage image) {
        var id = assets.createProcessed(input.owner, image).id();
        input.selection.verify(assets.readPixels(input.owner, id));
        return id;
    }
}
