import React from 'react';

interface JrsLogoProps {
  size?: number;
  animated?: boolean;
  inverted?: boolean;
}

export function JrsLogo({ size = 34, animated = false, inverted = false }: JrsLogoProps) {
  const strokePrimary = inverted ? '#FFFFFF' : '#1D4ED8';
  const strokeSecondary = inverted ? '#93C5FD' : '#0F766E';
  const bgFill = inverted ? 'rgba(255,255,255,0.12)' : '#EFF4FF';
  const borderStroke = inverted ? 'rgba(255,255,255,0.22)' : '#DBEAFE';

  return (
    <svg
      width={size}
      height={size}
      viewBox="0 0 40 40"
      fill="none"
      xmlns="http://www.w3.org/2000/svg"
      aria-hidden="true"
      className="shrink-0"
    >
      <rect
        x="2"
        y="2"
        width="36"
        height="36"
        rx="10"
        fill={bgFill}
        stroke={borderStroke}
        strokeWidth="1.25"
      />
      {/* Open geometric book / prism chevron */}
      <path
        d="M11 26.5V14.5L20 10.5L29 14.5V26.5L20 22.5L11 26.5Z"
        stroke={strokePrimary}
        strokeWidth="2.1"
        strokeLinejoin="round"
        strokeLinecap="round"
        className={animated ? 'animate-jrs-draw' : undefined}
      />
      <path
        d="M20 10.5V22.5"
        stroke={strokeSecondary}
        strokeWidth="2"
        strokeLinecap="round"
        className={animated ? 'animate-jrs-draw' : undefined}
      />
      <path
        d="M15.5 28.5L20 26.5L24.5 28.5"
        stroke={strokeSecondary}
        strokeWidth="2"
        strokeLinecap="round"
        strokeLinejoin="round"
        className={animated ? 'animate-jrs-draw' : undefined}
      />
    </svg>
  );
}
