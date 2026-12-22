import React, { useCallback, useEffect, useRef, useState } from 'react';
import Hls from 'hls.js';
import dashjs from 'dashjs';
import {
  AlertCircle,
  Loader2,
  Maximize2,
  Minimize2,
  Pause,
  PictureInPicture2,
  Play,
  RefreshCw,
  RotateCcw,
  RotateCw,
  Volume2,
  VolumeX,
  X,
} from 'lucide-react';
import type { ActiveVideoSession } from '../types';
import { buildStreamProxyUrl, formatDuration } from '../lib/courseParser';
import { getVideoProgress, saveVideoProgress } from '../lib/cacheStore';
import { getOfflineBlob } from '../lib/downloadManager';

interface VideoPlayerModalProps {
  session: ActiveVideoSession;
  onClose: () => void;
}

const SPEED_OPTIONS = [0.75, 1.0, 1.25, 1.5, 1.75, 2.0, 2.25, 2.5, 2.75, 3.0];

interface QualityLevel {
  index: number;
  label: string;
}

export function VideoPlayerModal({ session, onClose }: VideoPlayerModalProps) {
  const containerRef = useRef<HTMLDivElement>(null);
  const videoRef = useRef<HTMLVideoElement>(null);
  const hlsRef = useRef<Hls | null>(null);
  const dashRef = useRef<dashjs.MediaPlayerClass | null>(null);
  const blobUrlRef = useRef<string | null>(null);
  const hideTimerRef = useRef<number | null>(null);
  const lastSavedSecRef = useRef<number>(0);
  const tapTimerRef = useRef<number | null>(null);

  const [playing, setPlaying] = useState(false);
  const [buffering, setBuffering] = useState(true);
  const [currentTime, setCurrentTime] = useState(0);
  const [duration, setDuration] = useState(0);
  const [bufferedEnd, setBufferedEnd] = useState(0);
  const [volume, setVolume] = useState(1);
  const [muted, setMuted] = useState(false);
  const [playbackRate, setPlaybackRate] = useState(1.0);
  const [isFullscreen, setIsFullscreen] = useState(false);
  const [controlsVisible, setControlsVisible] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [reloadNonce, setReloadNonce] = useState(0);
  const [showSpeedMenu, setShowSpeedMenu] = useState(false);
  const [showQualityMenu, setShowQualityMenu] = useState(false);
  const [qualityLevels, setQualityLevels] = useState<QualityLevel[]>([]);
  const [activeQuality, setActiveQuality] = useState<number>(-1);
  const [resumeBannerSec, setResumeBannerSec] = useState<number | null>(null);
  const [seekPreviewSec, setSeekPreviewSec] = useState<number | null>(null);

  const persistPosition = useCallback(
    (timeSec: number, durSec: number, rate: number) => {
      if (timeSec < 2) return;
      saveVideoProgress({
        itemId: session.id,
        title: session.title,
        course: session.course,
        url: session.url,
        token: session.token,
        isOffline: session.isOffline,
        savedId: session.savedId,
        positionSec: timeSec,
        durationSec: durSec,
        playbackRate: rate,
        updatedAt: Date.now(),
      });
    },
    [session],
  );

  const scheduleHideControls = useCallback(() => {
    if (hideTimerRef.current) window.clearTimeout(hideTimerRef.current);
    setControlsVisible(true);
    hideTimerRef.current = window.setTimeout(() => {
      if (videoRef.current && !videoRef.current.paused) {
        setControlsVisible(false);
        setShowSpeedMenu(false);
        setShowQualityMenu(false);
      }
    }, 3200);
  }, []);

  // Load media source once per session / explicit reload (NEVER on resize or rotation)
  useEffect(() => {
    const video = videoRef.current;
    if (!video) return;

    let cancelled = false;
    setError(null);
    setBuffering(true);
    setQualityLevels([]);
    setActiveQuality(-1);

    const saved = getVideoProgress(session.id);
    const savedPos =
      saved && saved.positionSec > 5 && (!saved.durationSec || saved.positionSec < saved.durationSec - 10)
        ? saved.positionSec
        : 0;
    const savedRate = saved?.playbackRate || 1.0;

    if (savedPos > 0) {
      setResumeBannerSec(savedPos);
    }

    const cleanupEngines = () => {
      if (hlsRef.current) {
        hlsRef.current.destroy();
        hlsRef.current = null;
      }
      if (dashRef.current) {
        try {
          dashRef.current.reset();
        } catch {
          // ignore
        }
        dashRef.current = null;
      }
      if (blobUrlRef.current) {
        URL.revokeObjectURL(blobUrlRef.current);
        blobUrlRef.current = null;
      }
    };

    cleanupEngines();

    const applySavedRateAndStart = () => {
      if (cancelled || !videoRef.current) return;
      videoRef.current.playbackRate = savedRate;
      setPlaybackRate(savedRate);
      if (savedPos > 0) {
        try {
          videoRef.current.currentTime = savedPos;
        } catch {
          // will seek once metadata is ready
        }
      }
      void videoRef.current.play().catch(() => {
        // Browser autoplay policy may require tap
      });
    };

    const setup = async () => {
      // 1. Offline Blob playback path (zero network overhead, fast seeking)
      if (session.isOffline && session.savedId) {
        const blob = await getOfflineBlob(session.savedId);
        if (cancelled) return;
        if (!blob) {
          setError('Offline copy could not be found in browser storage.');
          setBuffering(false);
          return;
        }
        const objectUrl = URL.createObjectURL(blob);
        blobUrlRef.current = objectUrl;
        video.src = objectUrl;
        video.load();
        applySavedRateAndStart();
        return;
      }

      // 2. Online streaming path
      const proxyUrl = buildStreamProxyUrl(session.url, session.token, session.format);

      if (session.format === 'hls') {
        if (Hls.isSupported()) {
          const hls = new Hls({
            enableWorker: true,
            lowLatencyMode: false,
            maxBufferLength: 30,
            maxMaxBufferLength: 60,
            maxBufferSize: 60 * 1000 * 1000,
            backBufferLength: 30,
            startFragPrefetch: true,
            fragLoadingMaxRetry: 4,
            manifestLoadingMaxRetry: 3,
            levelLoadingMaxRetry: 3,
            abrEwmaDefaultEstimate: 2500000,
          });
          hlsRef.current = hls;
          hls.loadSource(proxyUrl);
          hls.attachMedia(video);

          hls.on(Hls.Events.MANIFEST_PARSED, (_e, data) => {
            if (cancelled) return;
            if (data.levels && data.levels.length > 1) {
              const levels: QualityLevel[] = data.levels
                .map((lvl, idx) => ({
                  index: idx,
                  label: lvl.height
                    ? `${lvl.height}p`
                    : `${Math.round(lvl.bitrate / 1000)} kbps`,
                }))
                .reverse();
              setQualityLevels(levels);
            }
            applySavedRateAndStart();
          });

          hls.on(Hls.Events.ERROR, (_e, data) => {
            if (cancelled) return;
            if (data.fatal) {
              if (data.type === Hls.ErrorTypes.NETWORK_ERROR) {
                hls.startLoad();
              } else if (data.type === Hls.ErrorTypes.MEDIA_ERROR) {
                hls.recoverMediaError();
              } else {
                setError(
                  `Stream playback error (${data.details || 'unknown'}). The link may have expired.`,
                );
                setBuffering(false);
                hls.destroy();
                hlsRef.current = null;
              }
            }
          });
        } else if (video.canPlayType('application/vnd.apple.mpegurl')) {
          video.src = proxyUrl;
          video.load();
          applySavedRateAndStart();
        } else {
          setError('HLS playback is not supported in this browser.');
          setBuffering(false);
        }
        return;
      }

      if (session.format === 'dash') {
        const player = dashjs.MediaPlayer().create();
        dashRef.current = player;
        player.updateSettings({
          streaming: {
            buffer: {
              fastSwitchEnabled: true,
              bufferTimeAtTopQuality: 25,
              bufferTimeAtTopQualityLongForm: 45,
            },
            abr: {
              autoSwitchBitrate: { video: true, audio: true },
            },
          },
        });
        player.initialize(video, proxyUrl, true);
        player.on(dashjs.MediaPlayer.events.ERROR, () => {
          if (cancelled) return;
          setError('Unable to play DASH stream. The link may have expired or been restricted.');
          setBuffering(false);
        });
        applySavedRateAndStart();
        return;
      }

      // 3. Direct MP4 progressive stream (server supports HTTP Range seeking)
      video.src = proxyUrl;
      video.load();
      applySavedRateAndStart();
    };

    void setup();

    return () => {
      cancelled = true;
      if (videoRef.current) {
        persistPosition(
          videoRef.current.currentTime,
          videoRef.current.duration || 0,
          videoRef.current.playbackRate || 1,
        );
      }
      cleanupEngines();
    };
  }, [session.id, session.url, session.token, session.format, session.isOffline, session.savedId, reloadNonce, persistPosition]);

  // Fullscreen & orientation change listeners
  useEffect(() => {
    const onFsChange = () => {
      const fs = Boolean(document.fullscreenElement);
      setIsFullscreen(fs);
      if (!fs) {
        const orientation = screen.orientation as ScreenOrientation & {
          unlock?: () => void;
          lock?: (mode: string) => Promise<void>;
        };
        try {
          orientation?.unlock?.();
        } catch {
          // ignore unsupported orientation API
        }
      }
    };
    document.addEventListener('fullscreenchange', onFsChange);
    return () => document.removeEventListener('fullscreenchange', onFsChange);
  }, []);

  const toggleFullscreen = useCallback(async () => {
    const el = containerRef.current;
    if (!el) return;
    const orientation = screen.orientation as ScreenOrientation & {
      lock?: (mode: string) => Promise<void>;
      unlock?: () => void;
    };

    try {
      if (!document.fullscreenElement) {
        await el.requestFullscreen();
        try {
          await orientation?.lock?.('landscape');
        } catch {
          // Desktop browsers don't require orientation lock
        }
      } else {
        await document.exitFullscreen();
        try {
          orientation?.unlock?.();
        } catch {
          // ignore
        }
      }
    } catch {
      // Fallback: ignore if browser disallows fullscreen
    }
  }, []);

  const togglePlay = useCallback(() => {
    const video = videoRef.current;
    if (!video) return;
    if (video.paused) {
      void video.play().catch(() => {});
    } else {
      video.pause();
    }
    scheduleHideControls();
  }, [scheduleHideControls]);

  const seekBy = useCallback(
    (deltaSec: number) => {
      const video = videoRef.current;
      if (!video) return;
      const target = Math.max(0, Math.min(video.duration || Infinity, video.currentTime + deltaSec));
      video.currentTime = target;
      setCurrentTime(target);
      scheduleHideControls();
    },
    [scheduleHideControls],
  );

  const toggleMute = useCallback(() => {
    const video = videoRef.current;
    if (!video) return;
    video.muted = !video.muted;
    setMuted(video.muted);
  }, []);

  const togglePip = useCallback(async () => {
    const video = videoRef.current;
    if (!video || !document.pictureInPictureEnabled) return;
    try {
      if (document.pictureInPictureElement) {
        await document.exitPictureInPicture();
      } else {
        await video.requestPictureInPicture();
      }
    } catch {
      // ignore
    }
  }, []);

  const handleClose = useCallback(() => {
    if (videoRef.current) {
      persistPosition(
        videoRef.current.currentTime,
        videoRef.current.duration || 0,
        videoRef.current.playbackRate || 1,
      );
    }
    if (document.fullscreenElement) {
      void document.exitFullscreen().catch(() => {});
    }
    onClose();
  }, [onClose, persistPosition]);

  // Keyboard shortcuts
  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.target instanceof HTMLInputElement || e.target instanceof HTMLTextAreaElement) return;
      if (e.key === ' ' || e.key.toLowerCase() === 'k') {
        e.preventDefault();
        togglePlay();
      } else if (e.key === 'ArrowLeft' || e.key.toLowerCase() === 'j') {
        e.preventDefault();
        seekBy(-10);
      } else if (e.key === 'ArrowRight' || e.key.toLowerCase() === 'l') {
        e.preventDefault();
        seekBy(10);
      } else if (e.key.toLowerCase() === 'f') {
        e.preventDefault();
        void toggleFullscreen();
      } else if (e.key.toLowerCase() === 'm') {
        e.preventDefault();
        toggleMute();
      } else if (e.key === 'Escape' && !document.fullscreenElement) {
        handleClose();
      }
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [togglePlay, seekBy, toggleFullscreen, toggleMute, handleClose]);

  const handleStageClick = () => {
    if (tapTimerRef.current) {
      window.clearTimeout(tapTimerRef.current);
      tapTimerRef.current = null;
      void toggleFullscreen();
      return;
    }
    tapTimerRef.current = window.setTimeout(() => {
      tapTimerRef.current = null;
      if (controlsVisible && playing) {
        setControlsVisible(false);
        setShowSpeedMenu(false);
        setShowQualityMenu(false);
      } else {
        scheduleHideControls();
      }
    }, 230);
  };

  const progressPct = duration > 0 ? Math.min(100, (currentTime / duration) * 100) : 0;
  const bufferedPct = duration > 0 ? Math.min(100, (bufferedEnd / duration) * 100) : 0;

  return (
    <div
      ref={containerRef}
      role="dialog"
      aria-modal="true"
      aria-label={`Playing ${session.title}`}
      onMouseMove={scheduleHideControls}
      className="fixed inset-0 z-50 flex flex-col bg-[#080C16] text-white select-none animate-jrs-fade-in"
    >
      {/* Top Bar Overlay */}
      <div
        className={`absolute inset-x-0 top-0 z-20 flex items-center justify-between gap-4 bg-gradient-to-b from-black/80 via-black/40 to-transparent px-4 py-4 sm:px-6 transition-opacity duration-200 ${
          controlsVisible || error ? 'opacity-100' : 'opacity-0 pointer-events-none'
        }`}
      >
        <div className="min-w-0">
          <p className="truncate font-display text-sm sm:text-base font-semibold text-white">
            {session.title}
          </p>
          <p className="truncate text-xs text-slate-300">
            {session.isOffline ? 'Offline copy' : `${session.format.toUpperCase()} stream`}
          </p>
        </div>

        <button
          type="button"
          onClick={handleClose}
          aria-label="Close player"
          className="inline-flex h-10 w-10 shrink-0 items-center justify-center rounded-full bg-white/10 text-white hover:bg-white/20 transition-colors focus:outline-none focus-visible:ring-2 focus-visible:ring-white"
        >
          <X className="h-5 w-5" />
        </button>
      </div>

      {/* Main Video Stage */}
      <div
        onClick={handleStageClick}
        className="relative flex flex-1 items-center justify-center overflow-hidden bg-black cursor-pointer"
      >
        <video
          ref={videoRef}
          playsInline
          preload="auto"
          className="h-full w-full object-contain"
          onPlay={() => {
            setPlaying(true);
            scheduleHideControls();
          }}
          onPause={() => {
            setPlaying(false);
            setControlsVisible(true);
            if (videoRef.current) {
              persistPosition(
                videoRef.current.currentTime,
                videoRef.current.duration || 0,
                videoRef.current.playbackRate || 1,
              );
            }
          }}
          onWaiting={() => setBuffering(true)}
          onCanPlay={() => setBuffering(false)}
          onPlaying={() => setBuffering(false)}
          onSeeking={() => setBuffering(true)}
          onSeeked={() => setBuffering(false)}
          onLoadedMetadata={(e) => {
            const v = e.currentTarget;
            setDuration(Number.isFinite(v.duration) ? v.duration : 0);
            setBuffering(false);
          }}
          onTimeUpdate={(e) => {
            const v = e.currentTarget;
            setCurrentTime(v.currentTime);
            if (v.buffered.length > 0) {
              setBufferedEnd(v.buffered.end(v.buffered.length - 1));
            }
            if (Math.abs(v.currentTime - lastSavedSecRef.current) >= 4) {
              lastSavedSecRef.current = v.currentTime;
              persistPosition(v.currentTime, v.duration || 0, v.playbackRate || 1);
            }
          }}
          onError={() => {
            if (!error) {
              setError('Video could not be loaded. Check your connection or retry.');
              setBuffering(false);
            }
          }}
        />

        {/* Buffering Spinner */}
        {buffering && !error && (
          <div className="pointer-events-none absolute inset-0 flex items-center justify-center">
            <div className="flex items-center gap-2 rounded-full bg-black/65 px-4 py-2 text-xs text-white backdrop-blur-xs">
              <Loader2 className="h-4 w-4 animate-spin text-[#60A5FA]" />
              <span>Buffering</span>
            </div>
          </div>
        )}

        {/* Resume Notice */}
        {resumeBannerSec && !error && (
          <div
            onClick={(e) => e.stopPropagation()}
            className="absolute bottom-24 left-1/2 z-20 flex -translate-x-1/2 items-center gap-3 rounded-lg bg-[#0F172A]/95 border border-white/15 px-4 py-2 text-xs text-white shadow-lg"
          >
            <span className="tabular-nums">
              Resumed at {formatDuration(resumeBannerSec)}
            </span>
            <button
              type="button"
              onClick={() => {
                if (videoRef.current) videoRef.current.currentTime = 0;
                setResumeBannerSec(null);
              }}
              className="font-semibold text-[#60A5FA] hover:underline whitespace-nowrap"
            >
              Start over
            </button>
            <button
              type="button"
              aria-label="Dismiss resume notice"
              onClick={() => setResumeBannerSec(null)}
              className="text-slate-400 hover:text-white"
            >
              <X className="h-3.5 w-3.5" />
            </button>
          </div>
        )}

        {/* Error Overlay */}
        {error && (
          <div
            onClick={(e) => e.stopPropagation()}
            className="absolute inset-0 z-30 flex flex-col items-center justify-center gap-4 bg-[#080C16]/95 p-6 text-center"
          >
            <div className="flex h-12 w-12 items-center justify-center rounded-full bg-red-500/15 text-red-400">
              <AlertCircle className="h-6 w-6" />
            </div>
            <div className="space-y-1 max-w-md">
              <p className="font-display text-lg font-semibold text-white">Playback issue</p>
              <p className="text-sm text-slate-300">{error}</p>
            </div>
            <div className="flex items-center gap-3">
              <button
                type="button"
                onClick={() => setReloadNonce((n) => n + 1)}
                className="inline-flex items-center gap-2 rounded-lg bg-[#1D4ED8] px-4 py-2 text-sm font-medium text-white hover:bg-[#1E40AF]"
              >
                <RefreshCw className="h-4 w-4" />
                Retry stream
              </button>
              <button
                type="button"
                onClick={handleClose}
                className="rounded-lg border border-white/20 px-4 py-2 text-sm font-medium text-white hover:bg-white/10"
              >
                Close
              </button>
            </div>
          </div>
        )}
      </div>

      {/* Bottom Controls Overlay */}
      <div
        onClick={(e) => e.stopPropagation()}
        className={`absolute inset-x-0 bottom-0 z-20 bg-gradient-to-t from-black/90 via-black/60 to-transparent px-4 pb-4 pt-10 sm:px-6 transition-opacity duration-200 ${
          controlsVisible && !error ? 'opacity-100' : 'opacity-0 pointer-events-none'
        }`}
      >
        {/* Interactive Scrub Bar */}
        <div className="relative mb-3 flex items-center group">
          <div className="relative h-1.5 w-full rounded-full bg-white/25 overflow-hidden">
            <div
              className="absolute inset-y-0 left-0 bg-white/35"
              style={{ width: `${bufferedPct}%` }}
            />
            <div
              className="absolute inset-y-0 left-0 bg-[#3B82F6]"
              style={{ width: `${progressPct}%` }}
            />
          </div>
          <input
            type="range"
            aria-label="Seek video"
            min={0}
            max={duration || 100}
            step={0.5}
            value={seekPreviewSec ?? currentTime}
            onChange={(e) => {
              const val = Number(e.target.value);
              setSeekPreviewSec(val);
            }}
            onMouseUp={(e) => {
              const val = Number(e.currentTarget.value);
              if (videoRef.current) videoRef.current.currentTime = val;
              setCurrentTime(val);
              setSeekPreviewSec(null);
            }}
            onTouchEnd={(e) => {
              const val = Number(e.currentTarget.value);
              if (videoRef.current) videoRef.current.currentTime = val;
              setCurrentTime(val);
              setSeekPreviewSec(null);
            }}
            className="absolute inset-0 h-6 -top-2 w-full cursor-pointer opacity-0"
          />
        </div>

        {/* Control Row */}
        <div className="flex flex-wrap items-center justify-between gap-2">
          {/* Left: Play, -10, +10, Volume, Time */}
          <div className="flex items-center gap-1.5 sm:gap-2">
            <button
              type="button"
              onClick={togglePlay}
              aria-label={playing ? 'Pause' : 'Play'}
              className="inline-flex h-10 w-10 items-center justify-center rounded-lg hover:bg-white/15 transition-colors"
            >
              {playing ? <Pause className="h-5 w-5 fill-current" /> : <Play className="h-5 w-5 fill-current" />}
            </button>

            <button
              type="button"
              onClick={() => seekBy(-10)}
              aria-label="Rewind 10 seconds"
              className="inline-flex h-10 w-10 items-center justify-center rounded-lg hover:bg-white/15 transition-colors"
            >
              <RotateCcw className="h-4 w-4" />
            </button>

            <button
              type="button"
              onClick={() => seekBy(10)}
              aria-label="Forward 10 seconds"
              className="inline-flex h-10 w-10 items-center justify-center rounded-lg hover:bg-white/15 transition-colors"
            >
              <RotateCw className="h-4 w-4" />
            </button>

            <div className="hidden sm:flex items-center gap-1.5">
              <button
                type="button"
                onClick={toggleMute}
                aria-label={muted ? 'Unmute' : 'Mute'}
                className="inline-flex h-9 w-9 items-center justify-center rounded-lg hover:bg-white/15 transition-colors"
              >
                {muted || volume === 0 ? <VolumeX className="h-4 w-4" /> : <Volume2 className="h-4 w-4" />}
              </button>
              <input
                type="range"
                aria-label="Volume"
                min={0}
                max={1}
                step={0.05}
                value={muted ? 0 : volume}
                onChange={(e) => {
                  const val = Number(e.target.value);
                  setVolume(val);
                  if (videoRef.current) {
                    videoRef.current.volume = val;
                    videoRef.current.muted = val === 0;
                  }
                  setMuted(val === 0);
                }}
                className="w-16 accent-[#3B82F6] cursor-pointer"
              />
            </div>

            <span className="ml-1 font-mono text-xs text-slate-200 tabular-nums whitespace-nowrap">
              {formatDuration(seekPreviewSec ?? currentTime)} / {formatDuration(duration)}
            </span>
          </div>

          {/* Right: Quality, Speed, PiP, Fullscreen */}
          <div className="flex items-center gap-1.5">
            {qualityLevels.length > 1 && (
              <div className="relative">
                <button
                  type="button"
                  onClick={() => {
                    setShowQualityMenu((v) => !v);
                    setShowSpeedMenu(false);
                  }}
                  className="rounded-lg bg-white/10 px-2.5 py-1.5 font-mono text-xs font-medium text-white hover:bg-white/20 whitespace-nowrap"
                >
                  {activeQuality === -1
                    ? 'Auto'
                    : qualityLevels.find((q) => q.index === activeQuality)?.label || 'Auto'}
                </button>
                {showQualityMenu && (
                  <div className="absolute bottom-11 right-0 min-w-[110px] rounded-lg border border-white/15 bg-[#0F172A] p-1 shadow-xl">
                    <button
                      type="button"
                      onClick={() => {
                        if (hlsRef.current) hlsRef.current.currentLevel = -1;
                        setActiveQuality(-1);
                        setShowQualityMenu(false);
                      }}
                      className={`w-full rounded px-3 py-1.5 text-left text-xs ${
                        activeQuality === -1 ? 'bg-[#1D4ED8] text-white' : 'text-slate-200 hover:bg-white/10'
                      }`}
                    >
                      Auto
                    </button>
                    {qualityLevels.map((lvl) => (
                      <button
                        key={lvl.index}
                        type="button"
                        onClick={() => {
                          if (hlsRef.current) hlsRef.current.currentLevel = lvl.index;
                          setActiveQuality(lvl.index);
                          setShowQualityMenu(false);
                        }}
                        className={`w-full rounded px-3 py-1.5 text-left font-mono text-xs ${
                          activeQuality === lvl.index
                            ? 'bg-[#1D4ED8] text-white'
                            : 'text-slate-200 hover:bg-white/10'
                        }`}
                      >
                        {lvl.label}
                      </button>
                    ))}
                  </div>
                )}
              </div>
            )}

            <div className="relative">
              <button
                type="button"
                onClick={() => {
                  setShowSpeedMenu((v) => !v);
                  setShowQualityMenu(false);
                }}
                className="rounded-lg bg-white/10 px-2.5 py-1.5 font-mono text-xs font-medium text-white hover:bg-white/20 tabular-nums whitespace-nowrap"
              >
                {playbackRate.toFixed(playbackRate % 1 === 0 ? 1 : 2).replace(/0$/, '')}×
              </button>
              {showSpeedMenu && (
                <div className="absolute bottom-11 right-0 max-h-60 overflow-y-auto min-w-[92px] rounded-lg border border-white/15 bg-[#0F172A] p-1 shadow-xl">
                  {SPEED_OPTIONS.map((rate) => (
                    <button
                      key={rate}
                      type="button"
                      onClick={() => {
                        if (videoRef.current) videoRef.current.playbackRate = rate;
                        setPlaybackRate(rate);
                        setShowSpeedMenu(false);
                      }}
                      className={`w-full rounded px-3 py-1.5 text-left font-mono text-xs tabular-nums ${
                        playbackRate === rate
                          ? 'bg-[#1D4ED8] text-white'
                          : 'text-slate-200 hover:bg-white/10'
                      }`}
                    >
                      {rate}×
                    </button>
                  ))}
                </div>
              )}
            </div>

            {typeof document !== 'undefined' && document.pictureInPictureEnabled && (
              <button
                type="button"
                onClick={() => void togglePip()}
                aria-label="Picture in picture"
                className="hidden sm:inline-flex h-9 w-9 items-center justify-center rounded-lg hover:bg-white/15 transition-colors"
              >
                <PictureInPicture2 className="h-4 w-4" />
              </button>
            )}

            <button
              type="button"
              onClick={() => void toggleFullscreen()}
              aria-label={isFullscreen ? 'Exit fullscreen' : 'Enter fullscreen'}
              className="inline-flex h-10 w-10 items-center justify-center rounded-lg bg-white/10 hover:bg-white/20 transition-colors"
            >
              {isFullscreen ? (
                <Minimize2 className="h-4 w-4" />
              ) : (
                <Maximize2 className="h-4 w-4" />
              )}
            </button>
          </div>
        </div>
      </div>
    </div>
  );
}
