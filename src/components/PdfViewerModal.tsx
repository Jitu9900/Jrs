import React, { useCallback, useEffect, useRef, useState } from 'react';
import * as pdfjsLib from 'pdfjs-dist';
import pdfWorkerUrl from 'pdfjs-dist/build/pdf.worker.min.mjs?url';
import {
  AlertCircle,
  ChevronLeft,
  ChevronRight,
  Download,
  Loader2,
  Maximize2,
  Minimize2,
  RotateCw,
  X,
  ZoomIn,
  ZoomOut,
} from 'lucide-react';
import type { ActivePdfSession } from '../types';
import { buildStreamProxyUrl } from '../lib/courseParser';
import { getPdfProgress, savePdfProgress } from '../lib/cacheStore';
import { getOfflineBlob } from '../lib/downloadManager';

pdfjsLib.GlobalWorkerOptions.workerSrc = pdfWorkerUrl;

interface PdfViewerModalProps {
  session: ActivePdfSession;
  onClose: () => void;
  onDownload?: () => void;
}

interface PdfPageCanvasProps {
  doc: pdfjsLib.PDFDocumentProxy;
  pageNum: number;
  baseWidth: number;
  zoom: number;
  rotation: number;
  onVisible: (pageNum: number) => void;
}

const PdfPageCanvas = React.memo(function PdfPageCanvas({
  doc,
  pageNum,
  baseWidth,
  zoom,
  rotation,
  onVisible,
}: PdfPageCanvasProps) {
  const wrapperRef = useRef<HTMLDivElement>(null);
  const canvasRef = useRef<HTMLCanvasElement>(null);
  const [shouldRender, setShouldRender] = useState(pageNum <= 2);
  const [aspectRatio, setAspectRatio] = useState(1.414);

  useEffect(() => {
    const el = wrapperRef.current;
    if (!el) return;

    const renderObserver = new IntersectionObserver(
      (entries) => {
        if (entries.some((e) => e.isIntersecting)) {
          setShouldRender(true);
        }
      },
      { rootMargin: '600px 0px' },
    );
    renderObserver.observe(el);

    const activeObserver = new IntersectionObserver(
      (entries) => {
        const visible = entries.find((e) => e.isIntersecting && e.intersectionRatio >= 0.35);
        if (visible) onVisible(pageNum);
      },
      { threshold: [0.35, 0.6] },
    );
    activeObserver.observe(el);

    return () => {
      renderObserver.disconnect();
      activeObserver.disconnect();
    };
  }, [pageNum, onVisible]);

  useEffect(() => {
    if (!shouldRender) return;
    let cancelled = false;
    let renderTask: pdfjsLib.RenderTask | null = null;

    const renderPage = async () => {
      try {
        const page = await doc.getPage(pageNum);
        if (cancelled) return;
        const baseViewport = page.getViewport({ scale: 1, rotation });
        const targetCssWidth = Math.max(260, Math.round(baseWidth * zoom));
        const scale = targetCssWidth / baseViewport.width;
        const viewport = page.getViewport({ scale, rotation });
        setAspectRatio(viewport.height / viewport.width);

        const canvas = canvasRef.current;
        if (!canvas) return;
        const dpr = Math.min(window.devicePixelRatio || 1, 2);
        canvas.width = Math.round(viewport.width * dpr);
        canvas.height = Math.round(viewport.height * dpr);
        canvas.style.width = `${Math.round(viewport.width)}px`;
        canvas.style.height = `${Math.round(viewport.height)}px`;

        const ctx = canvas.getContext('2d', { alpha: false });
        if (!ctx) return;
        ctx.fillStyle = '#FFFFFF';
        ctx.fillRect(0, 0, canvas.width, canvas.height);

        renderTask = page.render({
          canvasContext: ctx,
          viewport,
          transform: dpr !== 1 ? [dpr, 0, 0, dpr, 0, 0] : undefined,
        });
        await renderTask.promise;
      } catch {
        // Render cancelled during zoom/rotation change
      }
    };

    void renderPage();

    return () => {
      cancelled = true;
      try {
        renderTask?.cancel();
      } catch {
        // ignore
      }
    };
  }, [doc, pageNum, baseWidth, zoom, rotation, shouldRender]);

  const widthPx = Math.max(260, Math.round(baseWidth * zoom));

  return (
    <div
      ref={wrapperRef}
      data-page={pageNum}
      className="relative mx-auto bg-white shadow-md"
      style={{
        width: `${widthPx}px`,
        minHeight: shouldRender ? undefined : `${Math.round(widthPx * aspectRatio)}px`,
      }}
    >
      <canvas ref={canvasRef} className="block" />
    </div>
  );
});

export function PdfViewerModal({ session, onClose, onDownload }: PdfViewerModalProps) {
  const modalRef = useRef<HTMLDivElement>(null);
  const scrollerRef = useRef<HTMLDivElement>(null);
  const restoredInitialPageRef = useRef(false);

  const [doc, setDoc] = useState<pdfjsLib.PDFDocumentProxy | null>(null);
  const [numPages, setNumPages] = useState(0);
  const [currentPage, setCurrentPage] = useState(1);
  const [pageInput, setPageInput] = useState('1');
  const [zoom, setZoom] = useState(1);
  const [rotation, setRotation] = useState(0);
  const [baseWidth, setBaseWidth] = useState(760);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [isFullscreen, setIsFullscreen] = useState(false);

  // Track container width smoothly without reloading the PDF document
  useEffect(() => {
    const updateWidth = () => {
      const w = scrollerRef.current?.clientWidth || window.innerWidth;
      setBaseWidth(Math.min(920, Math.max(300, w - 32)));
    };
    updateWidth();
    window.addEventListener('resize', updateWidth);
    return () => window.removeEventListener('resize', updateWidth);
  }, []);

  // Load PDF document once per session (kept alive across rotations/resizes!)
  useEffect(() => {
    let cancelled = false;
    let loadingTask: pdfjsLib.PDFDocumentLoadingTask | null = null;
    const saved = getPdfProgress(session.id);

    if (saved) {
      setZoom(Math.min(2.5, Math.max(0.6, saved.zoom || 1)));
      setCurrentPage(saved.page || 1);
      setPageInput(String(saved.page || 1));
    }

    const load = async () => {
      setLoading(true);
      setError(null);
      try {
        let dataSource: ArrayBuffer | string;
        if (session.isOffline && session.savedId) {
          const blob = await getOfflineBlob(session.savedId);
          if (!blob) throw new Error('Offline PDF copy could not be found.');
          dataSource = await blob.arrayBuffer();
        } else {
          dataSource = buildStreamProxyUrl(session.url, session.token, 'pdf');
        }

        loadingTask =
          typeof dataSource === 'string'
            ? pdfjsLib.getDocument({ url: dataSource })
            : pdfjsLib.getDocument({ data: dataSource });

        const loadedDoc = await loadingTask.promise;
        if (cancelled) {
          void loadedDoc.destroy();
          return;
        }
        setDoc(loadedDoc);
        setNumPages(loadedDoc.numPages);
        setLoading(false);
      } catch (err) {
        if (cancelled) return;
        const msg = err instanceof Error ? err.message : 'Unable to open PDF document';
        setError(msg);
        setLoading(false);
      }
    };

    void load();

    return () => {
      cancelled = true;
      void loadingTask?.destroy();
    };
  }, [session.id, session.url, session.token, session.isOffline, session.savedId]);

  // Restore saved page scroll position once pages mount
  useEffect(() => {
    if (!doc || numPages === 0 || restoredInitialPageRef.current) return;
    restoredInitialPageRef.current = true;
    const saved = getPdfProgress(session.id);
    if (saved && saved.page > 1 && saved.page <= numPages) {
      window.setTimeout(() => {
        const node = scrollerRef.current?.querySelector(`[data-page="${saved.page}"]`);
        node?.scrollIntoView({ block: 'start' });
      }, 160);
    }
  }, [doc, numPages, session.id]);

  // Persist page & zoom
  useEffect(() => {
    if (numPages === 0) return;
    savePdfProgress({
      itemId: session.id,
      title: session.title,
      course: session.course,
      url: session.url,
      token: session.token,
      isOffline: session.isOffline,
      savedId: session.savedId,
      page: currentPage,
      numPages,
      zoom,
      updatedAt: Date.now(),
    });
  }, [currentPage, numPages, zoom, session]);

  const jumpToPage = useCallback(
    (target: number) => {
      const clamped = Math.max(1, Math.min(numPages || 1, target));
      setCurrentPage(clamped);
      setPageInput(String(clamped));
      const node = scrollerRef.current?.querySelector(`[data-page="${clamped}"]`);
      node?.scrollIntoView({ behavior: 'smooth', block: 'start' });
    },
    [numPages],
  );

  const handlePageVisible = useCallback((pageNum: number) => {
    setCurrentPage(pageNum);
    setPageInput(String(pageNum));
  }, []);

  const toggleFullscreen = async () => {
    const el = modalRef.current;
    if (!el) return;
    try {
      if (!document.fullscreenElement) {
        await el.requestFullscreen();
        setIsFullscreen(true);
      } else {
        await document.exitFullscreen();
        setIsFullscreen(false);
      }
    } catch {
      // ignore
    }
  };

  useEffect(() => {
    const onFs = () => setIsFullscreen(Boolean(document.fullscreenElement));
    document.addEventListener('fullscreenchange', onFs);
    return () => document.removeEventListener('fullscreenchange', onFs);
  }, []);

  return (
    <div
      ref={modalRef}
      role="dialog"
      aria-modal="true"
      aria-label={`Viewing PDF: ${session.title}`}
      className="fixed inset-0 z-50 flex flex-col bg-[#0F172A] text-white animate-jrs-fade-in"
    >
      {/* Top Toolbar */}
      <header className="flex h-14 shrink-0 items-center justify-between gap-3 border-b border-white/10 bg-[#0B111E] px-3 sm:px-5">
        <div className="min-w-0 flex-1">
          <p className="truncate font-display text-sm font-semibold text-white">
            {session.title}
          </p>
          <p className="truncate text-[11px] text-slate-400">
            {session.isOffline ? 'Offline PDF' : 'PDF Document'}
          </p>
        </div>

        {/* Center / Controls */}
        <div className="flex items-center gap-1 sm:gap-2 shrink-0">
          {numPages > 0 && (
            <div className="flex items-center gap-1 rounded-lg bg-white/10 px-1 py-0.5">
              <button
                type="button"
                aria-label="Previous page"
                disabled={currentPage <= 1}
                onClick={() => jumpToPage(currentPage - 1)}
                className="inline-flex h-8 w-8 items-center justify-center rounded hover:bg-white/15 disabled:opacity-35"
              >
                <ChevronLeft className="h-4 w-4" />
              </button>
              <form
                onSubmit={(e) => {
                  e.preventDefault();
                  const parsed = Number.parseInt(pageInput, 10);
                  if (!Number.isNaN(parsed)) jumpToPage(parsed);
                }}
                className="flex items-center gap-1 font-mono text-xs tabular-nums"
              >
                <input
                  type="text"
                  inputMode="numeric"
                  aria-label="Page number"
                  value={pageInput}
                  onChange={(e) => setPageInput(e.target.value)}
                  onBlur={() => {
                    const parsed = Number.parseInt(pageInput, 10);
                    if (!Number.isNaN(parsed)) jumpToPage(parsed);
                    else setPageInput(String(currentPage));
                  }}
                  className="w-9 rounded bg-white/10 py-0.5 text-center text-white focus:outline-none focus:ring-1 focus:ring-[#60A5FA]"
                />
                <span className="text-slate-400">/ {numPages}</span>
              </form>
              <button
                type="button"
                aria-label="Next page"
                disabled={currentPage >= numPages}
                onClick={() => jumpToPage(currentPage + 1)}
                className="inline-flex h-8 w-8 items-center justify-center rounded hover:bg-white/15 disabled:opacity-35"
              >
                <ChevronRight className="h-4 w-4" />
              </button>
            </div>
          )}

          <div className="hidden md:flex items-center gap-1 rounded-lg bg-white/10 px-1 py-0.5">
            <button
              type="button"
              aria-label="Zoom out"
              onClick={() => setZoom((z) => Math.max(0.6, Number((z - 0.15).toFixed(2))))}
              className="inline-flex h-8 w-8 items-center justify-center rounded hover:bg-white/15"
            >
              <ZoomOut className="h-4 w-4" />
            </button>
            <button
              type="button"
              onClick={() => setZoom(1)}
              className="px-1.5 font-mono text-xs tabular-nums text-slate-200 hover:text-white"
              title="Reset zoom to fit width"
            >
              {Math.round(zoom * 100)}%
            </button>
            <button
              type="button"
              aria-label="Zoom in"
              onClick={() => setZoom((z) => Math.min(2.5, Number((z + 0.15).toFixed(2))))}
              className="inline-flex h-8 w-8 items-center justify-center rounded hover:bg-white/15"
            >
              <ZoomIn className="h-4 w-4" />
            </button>
          </div>

          <button
            type="button"
            aria-label="Rotate 90 degrees"
            onClick={() => setRotation((r) => (r + 90) % 360)}
            className="hidden sm:inline-flex h-9 w-9 items-center justify-center rounded-lg bg-white/10 hover:bg-white/20 transition-colors"
          >
            <RotateCw className="h-4 w-4" />
          </button>

          {!session.isOffline && onDownload && (
            <button
              type="button"
              aria-label="Save PDF offline"
              onClick={onDownload}
              className="hidden sm:inline-flex h-9 w-9 items-center justify-center rounded-lg bg-white/10 hover:bg-white/20 transition-colors"
            >
              <Download className="h-4 w-4" />
            </button>
          )}

          <button
            type="button"
            aria-label={isFullscreen ? 'Exit fullscreen' : 'Fullscreen'}
            onClick={() => void toggleFullscreen()}
            className="inline-flex h-9 w-9 items-center justify-center rounded-lg bg-white/10 hover:bg-white/20 transition-colors"
          >
            {isFullscreen ? <Minimize2 className="h-4 w-4" /> : <Maximize2 className="h-4 w-4" />}
          </button>

          <button
            type="button"
            aria-label="Close PDF viewer"
            onClick={onClose}
            className="inline-flex h-9 w-9 items-center justify-center rounded-lg bg-white/10 hover:bg-white/20 transition-colors"
          >
            <X className="h-4 w-4" />
          </button>
        </div>
      </header>

      {/* Scrollable Page Canvas Area */}
      <div
        ref={scrollerRef}
        className="flex-1 overflow-auto bg-[#111827] px-4 py-5 space-y-4"
      >
        {loading && (
          <div className="flex h-full flex-col items-center justify-center gap-3 text-slate-300">
            <Loader2 className="h-7 w-7 animate-spin text-[#A78BFA]" />
            <p className="text-sm">Opening document…</p>
          </div>
        )}

        {error && (
          <div className="mx-auto mt-16 max-w-md rounded-xl border border-red-500/30 bg-[#1E293B] p-6 text-center space-y-3">
            <div className="mx-auto flex h-11 w-11 items-center justify-center rounded-full bg-red-500/15 text-red-400">
              <AlertCircle className="h-5 w-5" />
            </div>
            <p className="font-display text-base font-semibold text-white">Unable to open PDF</p>
            <p className="text-sm text-slate-300">{error}</p>
            <button
              type="button"
              onClick={onClose}
              className="rounded-lg bg-white/10 px-4 py-2 text-xs font-medium text-white hover:bg-white/20"
            >
              Close
            </button>
          </div>
        )}

        {!loading && !error && doc && (
          <>
            {Array.from({ length: numPages }, (_, i) => i + 1).map((pageNum) => (
              <PdfPageCanvas
                key={pageNum}
                doc={doc}
                pageNum={pageNum}
                baseWidth={baseWidth}
                zoom={zoom}
                rotation={rotation}
                onVisible={handlePageVisible}
              />
            ))}
          </>
        )}
      </div>
    </div>
  );
}
