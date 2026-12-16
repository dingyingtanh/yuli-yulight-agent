package com.yuli.yulight.asset;

interface AssetStorage {

    /**
     * 为新素材生成写入存储和数据库的对象键。
     *
     * @param fileName 素材文件名，包含扩展名
     * @return 用于上传、读取和删除的完整对象键
     */
    default String keyForNewAsset(String fileName) {
        return fileName;
    }

    void put(String key, byte[] content, String contentType);

    byte[] read(String key);

    /** 返回对象元数据中的字节数，不读取图片内容。 */
    long size(String key);

    void delete(String key);
}
