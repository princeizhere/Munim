import { useEffect, useRef, useCallback } from 'react';
import { Mic, Square, Check, AlertCircle, Loader2, X } from 'lucide-react';
import type { CommandHistoryEntry } from '../hooks/useVoice';
import type { VoiceCommandResponse } from '../services/voiceApi';
import { formatQty } from '../lib/quantity';

interface VoicePanelProps {
  /** The microphone's level (0-1), updated every frame (useVoice); the meter here draws it. */
  audioLevelRef: { readonly current: number };
  interimTranscript: string;
  commandHistory: CommandHistoryEntry[];
  liveResults: VoiceCommandResponse[];
  error: string | null;
  isListening: boolean;
  /** Started, but the speech service isn't ready yet: nothing is heard, so the person waits to speak. */
  connecting?: boolean;
  /** Stopped: the microphone is off, and the final results of what was said are still on their way. */
  finishing?: boolean;
  /** Something said has no final result yet. */
  processing?: boolean;
  onStop: () => void;
  onStart: () => void;
  onClose: () => void;
}

function playBeep(frequency: number, duration: number) {
  try {
    const ctx = new AudioContext();
    const osc = ctx.createOscillator();
    const gain = ctx.createGain();
    osc.frequency.value = frequency;
    gain.gain.value = 0.15;
    osc.connect(gain);
    gain.connect(ctx.destination);
    osc.start();
    osc.stop(ctx.currentTime + duration / 1000);
    setTimeout(() => ctx.close(), duration + 100);
  } catch {
    // Audio not available
  }
}

function formatResponse(r: VoiceCommandResponse): string {
  if (!r.matched) return `"${r.productName || r.originalText}" — not found`;

  const name = r.matchedName || r.productName;
  // A change to a line already on the bill says what it is now, not "Added".
  if (r.action === 'EDIT_QTY' && r.quantity) return `${name}: quantity set to ${formatQty(r.quantity)}`;
  if (r.action === 'EDIT_PRICE' && r.price) return `${name}: rate set to Rs ${r.price}`;

  const parts: string[] = [];
  if (r.action === 'REMOVE') parts.push('Removed');
  else if (r.action === 'REMOVE_LAST') parts.push('Removed last item');
  else parts.push('Added');

  if (r.quantity && r.quantity !== 1) parts.push(`${formatQty(r.quantity)}x`);
  parts.push(r.matchedName || r.productName);
  if (r.price) parts.push(`@ Rs ${r.price}`);

  return parts.join(' ');
}

/** Phrases the Activity list shows: the latest ones, with their results. */
const ACTIVITY_SHOWN = 2;

/** Level bar i of the meter's 30, lit (coloured) or not. */
const barClass = (i: number, lit: boolean) =>
  `w-1.5 rounded-full transition-all duration-75 ${
    lit ? (i < 18 ? 'bg-green-500' : i < 24 ? 'bg-yellow-500' : 'bg-red-500') : 'bg-gray-200'
  }`;
const barHeight = (i: number, level: number) => `${Math.max(4, Math.sin((i / 30) * Math.PI) * 32 * (0.3 + level * 0.7))}px`;

export default function VoicePanel({
  audioLevelRef, interimTranscript, commandHistory, liveResults, error, isListening, connecting = false, finishing = false,
  processing = false, onStop, onStart, onClose,
}: VoicePanelProps) {
  const logRef = useRef<HTMLDivElement>(null);
  const lastBeepedIdRef = useRef(0);
  const ringRef = useRef<HTMLDivElement>(null);
  const barsRef = useRef<HTMLDivElement>(null);

  // The level meter (the ring and the bars) is drawn here once per frame, straight onto the
  // elements, while listening: nothing re-renders for it.
  useEffect(() => {
    if (!isListening) return;
    const ring = ringRef.current;
    let frame = 0;
    let shown = -1;
    const draw = () => {
      const level = audioLevelRef.current;
      if (Math.abs(level - shown) >= 0.005) {
        shown = level;
        if (ring) {
          ring.style.transform = `scale(${1 + level * 0.6})`;
          ring.style.background = `rgba(239, 68, 68, ${0.1 + level * 0.15})`;
        }
        barsRef.current?.childNodes.forEach((node, i) => {
          const bar = node as HTMLDivElement;
          bar.className = barClass(i, level > i / 30);
          bar.style.height = barHeight(i, level);
        });
      }
      frame = requestAnimationFrame(draw);
    };
    frame = requestAnimationFrame(draw);
    return () => {
      cancelAnimationFrame(frame);
      if (ring) ring.style.transform = 'scale(1)';
    };
  }, [isListening, audioLevelRef]);

  useEffect(() => {
    if (logRef.current) {
      logRef.current.scrollTop = logRef.current.scrollHeight;
    }
  }, [commandHistory]);

  // Audio feedback
  useEffect(() => {
    const latestDone = [...commandHistory]
      .reverse()
      .find(c => c.status !== 'processing');

    if (latestDone && latestDone.id > lastBeepedIdRef.current) {
      lastBeepedIdRef.current = latestDone.id;
      const hasMatch = latestDone.responses.some(r => r.matched);
      if (hasMatch) {
        playBeep(800, 150);
      } else {
        playBeep(300, 300);
      }
    }
  }, [commandHistory]);

  // The activity shows the latest phrases only, newest at the bottom (every result still applies to the bill).
  const recent = commandHistory.slice(-ACTIVITY_SHOWN);

  const getIcon = useCallback((r: VoiceCommandResponse) => {
    if (r.matched) return <Check size={14} className="text-green-600 flex-shrink-0" />;
    return <AlertCircle size={14} className="text-orange-500 flex-shrink-0" />;
  }, []);

  return (
      <div className="bg-white rounded-2xl shadow-2xl w-full sm:w-[420px] max-w-[420px] max-h-[80vh] sm:max-h-[60vh] flex flex-col overflow-hidden">
        {/* Header */}
        <div className="flex items-center justify-between px-5 sm:px-6 py-4 border-b border-gray-100">
          <h3 className="text-lg font-bold text-gray-800">Voice Command</h3>
          <button
            onClick={onClose}
            className="text-gray-400 hover:text-gray-600 transition-colors"
          >
            <X size={20} />
          </button>
        </div>

        {/* Mic area */}
        <div className="flex flex-col items-center py-6 sm:py-8 px-5 sm:px-6 overflow-y-auto">
          {/* Pulsing mic circle */}
          <div className="relative mb-5">
            <div
              ref={ringRef}
              className="absolute inset-0 rounded-full transition-transform duration-150"
              style={{
                transform: 'scale(1)',
                background: isListening ? 'rgba(239, 68, 68, 0.1)' : 'rgba(99, 102, 241, 0.1)',
              }}
            />
            <div
              className={`relative w-20 h-20 rounded-full flex items-center justify-center transition-colors ${
                isListening ? 'bg-red-500' : 'bg-indigo-500'
              }`}
            >
              <Mic size={32} className="text-white" />
            </div>
            {isListening && (
              <div className="absolute inset-0 rounded-full bg-red-400 opacity-20 animate-ping" />
            )}
          </div>

          {/* Status text */}
          <p className="text-sm text-gray-500 mb-4 flex items-center gap-1.5" role="status">
            {((finishing && !isListening) || connecting) && <Loader2 size={14} className="text-indigo-500 animate-spin" />}
            {connecting
              ? 'Connecting… wait a moment before speaking'
              : finishing && !isListening
              ? 'Finishing… adding what you said'
              : interimTranscript
                ? 'Hearing you...'
                : processing || commandHistory.some(c => c.status === 'processing')
                  ? 'Processing...'
                  : isListening
                    ? 'Listening... speak now'
                    : 'Stopped'}
          </p>

          {/* Audio level bars */}
          {isListening && (
            <div ref={barsRef} className="flex items-end gap-0.5 h-8 mb-4">
              {Array.from({ length: 30 }).map((_, i) => (
                <div key={i} className={barClass(i, false)} style={{ height: barHeight(i, 0) }} />
              ))}
            </div>
          )}

          {/* Live transcript */}
          {interimTranscript && (
            <div className="w-full px-4 py-3 bg-indigo-50 rounded-xl border border-indigo-100 mb-3">
              <div className="flex items-center gap-2">
                <span className="text-indigo-800 text-sm font-medium">{interimTranscript}</span>
                <span className="inline-block w-0.5 h-4 bg-indigo-500 animate-pulse" />
              </div>
              {liveResults.length > 0 && liveResults.some(r => r.matched) && (
                <div className="mt-2 flex flex-wrap gap-1.5">
                  {liveResults.filter(r => r.matched).map((r, idx) => (
                    <span key={idx} className="inline-flex items-center gap-1 px-2 py-0.5 bg-green-100 text-green-700 rounded-full text-xs font-medium">
                      <Check size={10} />
                      {r.quantity && r.quantity !== 1 ? `${formatQty(r.quantity)}x ` : ''}{r.matchedName || r.productName}
                      {r.price ? ` @ Rs ${r.price}` : ''}
                    </span>
                  ))}
                </div>
              )}
            </div>
          )}

          {/* Stop / Start button (Start works while a stopped session finishes in the background;
              Stop also cancels a start still connecting) */}
          {isListening || connecting ? (
            <button
              onClick={onStop}
              className="flex items-center gap-2 px-6 py-2.5 bg-red-600 text-white rounded-xl text-sm font-semibold hover:bg-red-700 transition-colors"
            >
              <Square size={14} fill="white" />
              Stop Listening
            </button>
          ) : (
            <button
              onClick={onStart}
              className="flex items-center gap-2 px-6 py-2.5 bg-indigo-600 text-white rounded-xl text-sm font-semibold hover:bg-indigo-700 transition-colors"
            >
              <Mic size={14} />
              Start Listening
            </button>
          )}
        </div>

        {/* Command history log */}
        {commandHistory.length > 0 && (
          <div className="border-t border-gray-100 px-5 sm:px-6 py-3">
            <p className="text-xs font-semibold text-gray-400 uppercase tracking-wider mb-2">Activity</p>
            <div ref={logRef} className="max-h-36 overflow-y-auto space-y-1.5">
              {recent.map(entry => (
                <div key={entry.id} className="text-sm">
                  {entry.transcript && entry.transcript !== '...' && (
                    <div className="text-gray-400 text-xs mb-0.5">"{entry.transcript}"</div>
                  )}

                  {entry.status === 'processing' && (
                    <div className="flex items-center gap-2">
                      <Loader2 size={14} className="text-indigo-500 animate-spin flex-shrink-0" />
                      <span className="text-gray-500">Transcribing...</span>
                    </div>
                  )}

                  {entry.status === 'error' && (
                    <div className="flex items-center gap-2">
                      <AlertCircle size={14} className="text-red-500 flex-shrink-0" />
                      <span className="text-red-600">{entry.error || 'Error'}</span>
                    </div>
                  )}

                  {entry.status === 'success' && entry.responses.map((r, idx) => (
                    <div key={idx} className="flex items-center gap-2">
                      {getIcon(r)}
                      <span className={r.matched ? 'text-green-700 font-medium' : 'text-orange-600'}>
                        {formatResponse(r)}
                      </span>
                    </div>
                  ))}
                </div>
              ))}
            </div>
          </div>
        )}

        {error && (
          <div className="mx-5 sm:mx-6 mb-4 text-xs text-red-600 bg-red-50 rounded-lg px-3 py-2">
            {error}
          </div>
        )}
      </div>
  );
}
