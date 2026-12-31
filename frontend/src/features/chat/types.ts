import type { Citation, StageEntry } from '@/api/types';

export interface ChatUsage {
  totalTokens?: number;
  promptTokens?: number;
  completionTokens?: number;
  cost?: number;
  latencyMs?: number;
  ttftMs?: number;
  firstByteMs?: number;
  usageEstimated?: boolean;
}

export interface ChatError {
  code: string;
  message: string;
  traceId?: string;
}

export interface ChatMessage {
  id: string;
  role: 'user' | 'assistant';
  content: string;
  citations: Citation[];
  traceId?: string;
  intent?: string;
  exactMatch?: boolean;
  insufficientEvidence?: boolean;
  insufficientReason?: string | null;
  degraded?: boolean;
  failedPaths?: string[];
  usage?: ChatUsage;
  stages?: StageEntry[];
  streaming?: boolean;
  stopped?: boolean;
  error?: ChatError;
  feedback?: 'UP' | 'DOWN';
  createdAt: string;
}
