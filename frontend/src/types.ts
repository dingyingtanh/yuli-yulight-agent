export type Layer = {
  id: string;
  assetId: string;
  name: string;
  x: number;
  y: number;
  rotation: number;
  visible: boolean;
};

export type CanvasDocument = {
  schemaVersion: number;
  width: number;
  height: number;
  layers: Layer[];
};

export type Project = {
  id: string;
  title: string;
  revision: number;
  document: CanvasDocument;
  canUndo: boolean;
  canRedo: boolean;
};

export type ToolId = 'crop' | 'rotate' | 'adjust' | 'move' | 'visibility' | 'reorder';
export type ToolParams = Record<string, number | boolean>;
export type Asset = { id: string; contentType: string; width: number; height: number; contentUrl: string };
export type Step = { id: string; toolId: ToolId; layerId: string; params: ToolParams; dependsOn: string[] };
export type Plan = { id: string; projectId: string; baseRevision: number; status: string; steps: Step[]; runId?: string };

export type Run = {
  runId: string;
  status: string;
  lastEventSequence: number;
  projectId?: string;
  planId?: string;
  assetIds?: string[];
  message?: string;
  completedSteps?: number;
  totalSteps?: number;
};
