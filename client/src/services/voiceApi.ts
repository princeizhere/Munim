import api from './api';

export interface VoiceCommandResponse {
  action: string;
  productName: string;
  productId: number | null;
  matchedName: string | null;
  quantity: number;
  price: number | null;
  originalText: string;
  matched: boolean;
  message: string;
}

export const voiceApi = {
  /** Send audio blob to backend for Sarvam transcription + parsing */
  transcribeAndParse: (audio: Blob) => {
    const formData = new FormData();
    formData.append('audio', audio, 'command.webm');
    return api.post<VoiceCommandResponse[]>('/voice/transcribe-and-parse', formData, {
      headers: { 'Content-Type': 'multipart/form-data' },
    });
  },

  /** Send raw text for parsing (backward compat / testing) */
  parseCommand: (text: string, alternatives?: string[]) =>
    api.post<VoiceCommandResponse[]>('/voice/parse-command', { text, alternatives }),
};
