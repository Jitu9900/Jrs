import React, { useEffect, useState } from 'react';
import { JrsLogo } from './JrsLogo';

interface SplashScreenProps {
  onDone: () => void;
}

export function SplashScreen({ onDone }: SplashScreenProps) {
  const [exiting, setExiting] = useState(false);

  useEffect(() => {
    const prefersReduced =
      typeof window !== 'undefined' &&
      window.matchMedia('(prefers-reduced-motion: reduce)').matches;
    const holdMs = prefersReduced ? 300 : 1050;
    const exitMs = prefersReduced ? 120 : 280;

    const holdTimer = window.setTimeout(() => setExiting(true), holdMs);
    const doneTimer = window.setTimeout(() => onDone(), holdMs + exitMs);

    return () => {
      window.clearTimeout(holdTimer);
      window.clearTimeout(doneTimer);
    };
  }, [onDone]);

  return (
    <div
      role="status"
      aria-label="Loading JRS Mantra"
      onClick={() => {
        setExiting(true);
        window.setTimeout(onDone, 160);
      }}
      className={`fixed inset-0 z-50 flex flex-col items-center justify-center bg-[#0B111E] text-white transition-opacity duration-300 cursor-pointer ${
        exiting ? 'opacity-0 pointer-events-none' : 'opacity-100'
      }`}
    >
      <div className="flex flex-col items-center gap-5 px-6 text-center">
        <div
          className={`transition-transform duration-500 ${
            exiting ? 'scale-95' : 'scale-100'
          }`}
        >
          <JrsLogo size={68} animated inverted />
        </div>

        <div className="space-y-1.5 animate-jrs-fade-up">
          <h1 className="font-display text-3xl font-semibold tracking-tight text-white">
            JRS Mantra
          </h1>
          <p className="text-sm text-slate-300 tracking-wide">
            Courses, video lectures & offline study
          </p>
        </div>

        <div className="mt-2 h-0.5 w-36 overflow-hidden rounded-full bg-white/15">
          <div className="h-full w-full origin-left rounded-full bg-[#60A5FA] animate-jrs-indeterminate" />
        </div>
      </div>
    </div>
  );
}
