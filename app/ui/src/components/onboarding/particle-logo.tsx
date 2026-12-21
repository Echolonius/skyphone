import * as React from "react";
import { useReducedMotion } from "motion/react";
import { cn } from "@/lib/utils";

/** Geometry sampled from app/ui/assets/logo.svg (100-unit symbol view box, tilted 14°). */
export const SKYPHONE_ARC_PATH =
  "M86 22 Q75 18 65 22 Q62 23 58 23 H41 Q34 23 34 30 V60 Q34 65 30 67 L19 70 Q14 72 12 66 C-5 42 13 6 48 5 C70 4 79 10 86 22Z";

const SVG_NS = "http://www.w3.org/2000/svg";
const INTRO_DURATION_MS = 2200;
const HOLD_AFTER_DONE_MS = 140;
const MAX_DPR = 2;
const GRADIENT_SHADES = 10;

interface Particle {
  tx: number;
  ty: number;
  dx: number;
  dy: number;
  lag: number;
  dur: number;
  radius: number;
  startIdx: number;
  targetIdx: number;
  linger: boolean;
}

function mulberry32(seed: number) {
  let a = seed >>> 0;
  return () => {
    a = (a + 0x6d2b79f5) >>> 0;
    let t = Math.imul(a ^ (a >>> 15), 1 | a);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

function clamp01(v: number) {
  return v < 0 ? 0 : v > 1 ? 1 : v;
}

function smoothstep(t: number) {
  const x = clamp01(t);
  return x * x * (3 - 2 * x);
}

function hexToRgb(hex: string): [number, number, number] {
  const n = Number.parseInt(hex.slice(1), 16);
  return [(n >> 16) & 255, (n >> 8) & 255, n & 255];
}

function fillRoundedRect(
  ctx: CanvasRenderingContext2D,
  x: number,
  y: number,
  w: number,
  h: number,
  r: number,
) {
  ctx.beginPath();
  if (typeof ctx.roundRect === "function") {
    ctx.roundRect(x, y, w, h, r);
  } else {
    ctx.moveTo(x + r, y);
    ctx.arcTo(x + w, y, x + w, y + h, r);
    ctx.arcTo(x + w, y + h, x, y + h, r);
    ctx.arcTo(x, y + h, x, y, r);
    ctx.arcTo(x, y, x + w, y, r);
    ctx.closePath();
  }
  ctx.fill();
}

function traceSymbol(ctx: CanvasRenderingContext2D, arc: Path2D) {
  ctx.save();
  ctx.fill(arc);
  ctx.translate(50, 50);
  ctx.rotate(Math.PI);
  ctx.translate(-50, -50);
  ctx.fill(arc);
  ctx.restore();
  fillRoundedRect(ctx, 43, 27, 14, 4, 2);
}

const GRADIENT_STOPS: Array<{ at: number; light: string; dark: string }> = [
  { at: 0, light: "#0f2557", dark: "#1e3a8a" },
  { at: 0.28, light: "#1d4ed8", dark: "#1d4ed8" },
  { at: 0.58, light: "#399cf3", dark: "#399cf3" },
  { at: 0.8, light: "#5cd5fb", dark: "#7dd3fc" },
  { at: 1, light: "#4184f0", dark: "#60a5fa" },
];

function sampleGradientRgb(dist: number, dark: boolean): [number, number, number] {
  const t = clamp01(dist / 47);
  for (let i = 0; i < GRADIENT_STOPS.length - 1; i++) {
    const a = GRADIENT_STOPS[i];
    const b = GRADIENT_STOPS[i + 1];
    if (t <= b.at) {
      const k = (t - a.at) / (b.at - a.at);
      const ca = hexToRgb(dark ? a.dark : a.light);
      const cb = hexToRgb(dark ? b.dark : b.light);
      return [
        Math.round(ca[0] + (cb[0] - ca[0]) * k),
        Math.round(ca[1] + (cb[1] - ca[1]) * k),
        Math.round(ca[2] + (cb[2] - ca[2]) * k),
      ];
    }
  }
  return hexToRgb(dark ? "#60a5fa" : "#4184f0");
}

function createLogoGradient(ctx: CanvasRenderingContext2D, dark: boolean) {
  const grad = ctx.createRadialGradient(50, 50, 2, 50, 50, 47);
  for (const stop of GRADIENT_STOPS) {
    grad.addColorStop(stop.at, dark ? stop.dark : stop.light);
  }
  return grad;
}

function sampleInteriorPoints(arc: Path2D): Array<[number, number]> {
  const size = 120;
  const offscreen = document.createElement("canvas");
  offscreen.width = size;
  offscreen.height = size;
  const ctx = offscreen.getContext("2d", { willReadFrequently: true });
  if (!ctx) return [];
  ctx.scale(size / 100, size / 100);
  traceSymbol(ctx, arc);
  const data = ctx.getImageData(0, 0, size, size).data;
  const points: Array<[number, number]> = [];
  for (let y = 0; y < size; y++) {
    for (let x = 0; x < size; x++) {
      if (data[(y * size + x) * 4 + 3] > 140) {
        points.push([((x + 0.5) / size) * 100, ((y + 0.5) / size) * 100]);
      }
    }
  }
  offscreen.width = 0;
  offscreen.height = 0;
  return points;
}

function sampleOutlinePoints(): Array<[number, number]> {
  if (typeof SVGPathElement === "undefined") return [];
  const path = document.createElementNS(SVG_NS, "path");
  path.setAttribute("d", SKYPHONE_ARC_PATH);
  const total = path.getTotalLength();
  if (!Number.isFinite(total) || total <= 0) return [];
  const pts: Array<[number, number]> = [];
  const steps = 360;
  for (let i = 0; i < steps; i++) {
    const p = path.getPointAtLength((i / steps) * total);
    pts.push([p.x, p.y]);
    pts.push([100 - p.x, 100 - p.y]);
  }
  for (let i = 0; i < 40; i++) {
    const x = 43 + (i / 39) * 14;
    pts.push([x, 27], [x, 31]);
  }
  return pts;
}

function buildParticles(
  count: number,
  dark: boolean,
): { particles: Particle[]; paletteStyles: string[]; colorCount: number } {
  const rng = mulberry32(19);
  const arc = new Path2D(SKYPHONE_ARC_PATH);
  const interior = sampleInteriorPoints(arc);
  const outline = sampleOutlinePoints();
  const neutrals = dark
    ? ["#fafafa", "#e4e4e7", "#d4d4d8", "#a1a1aa", "#71717a", "#52525b"]
    : ["#18181b", "#3f3f46", "#52525b", "#71717a", "#a1a1aa", "#d4d4d8"];
  const accents = ["#399cf3", "#38bdf8", "#5cd5fb", dark ? "#93c5fd" : "#4184f0"];
  const gradientHex: string[] = [];
  for (let i = 0; i < GRADIENT_SHADES; i++) {
    const [r, g, b] = sampleGradientRgb((i / (GRADIENT_SHADES - 1)) * 47, dark);
    gradientHex.push(`rgb(${r}, ${g}, ${b})`);
  }
  const silverIdx = neutrals.length + accents.length + GRADIENT_SHADES;
  const paletteStyles = [
    ...neutrals,
    ...accents,
    ...gradientHex,
    dark ? "#e4e4e7" : "#94a3b8",
  ];
  const accentStart = neutrals.length;
  const gradientStart = accentStart + accents.length;
  const particles: Particle[] = [];

  for (let i = 0; i < count; i++) {
    let tx = 50;
    let ty = 50;
    const useOutline = outline.length > 0 && (interior.length === 0 || rng() < 0.5);
    if (useOutline) {
      const pt = outline[Math.floor(rng() * outline.length)];
      tx = pt[0] + (rng() - 0.5) * 0.45;
      ty = pt[1] + (rng() - 0.5) * 0.45;
    } else if (interior.length > 0) {
      const pt = interior[Math.floor(rng() * interior.length)];
      tx = pt[0] + (rng() - 0.5) * 0.3;
      ty = pt[1] + (rng() - 0.5) * 0.3;
    }

    const ox = tx - 50;
    const oy = ty - 50;
    const distFromCenter = Math.hypot(ox, oy);
    const angle = Math.atan2(oy, ox) + rng() * 1.75 - 0.875;
    const distance = 26 + rng() * 96;
    const isBlue = rng() < (dark ? 0.28 : 0.24);
    const startIdx = isBlue
      ? accentStart + Math.floor(rng() * accents.length)
      : Math.floor(rng() * neutrals.length);
    const shadeIdx = Math.min(
      GRADIENT_SHADES - 1,
      Math.round(clamp01(distFromCenter / 47) * (GRADIENT_SHADES - 1)),
    );
    const targetIdx = rng() < 0.16 ? silverIdx : gradientStart + shadeIdx;

    particles.push({
      tx,
      ty,
      dx: Math.cos(angle) * distance,
      dy: Math.sin(angle) * distance,
      lag: rng() * 0.28,
      dur: 0.44 + rng() * 0.12,
      radius: 0.42 + rng() * 0.72,
      startIdx,
      targetIdx,
      linger: rng() < 0.08,
    });
  }
  return { particles, paletteStyles, colorCount: paletteStyles.length };
}

export function SkyphoneMark({ className }: { className?: string }) {
  const gradId = React.useId();
  return (
    <svg viewBox="0 0 100 100" className={cn("block", className)} aria-hidden="true">
      <defs>
        <radialGradient id={gradId} gradientUnits="userSpaceOnUse" cx="50" cy="50" r="46">
          <stop offset="0" stopColor="#1e3a8a" />
          <stop offset=".3" stopColor="#1d4ed8" />
          <stop offset=".58" stopColor="#399cf3" />
          <stop offset=".8" stopColor="#5cd5fb" />
          <stop offset="1" stopColor="#4184f0" />
        </radialGradient>
      </defs>
      <g transform="rotate(14 50 50)" fill={`url(#${gradId})`}>
        <path d={SKYPHONE_ARC_PATH} />
        <path d={SKYPHONE_ARC_PATH} transform="rotate(180 50 50)" />
        <rect x="43" y="27" width="14" height="4" rx="2" />
      </g>
    </svg>
  );
}

interface ParticleLogoProps {
  dark: boolean;
  onComplete: () => void;
  onSkip: () => void;
  skipLabel: string;
  helloLabel: string;
  taglineLabel: string;
  /** Optional deterministic frame position (0..1) for visual regression captures. */
  freezeProgress?: number | null;
  className?: string;
}

export function ParticleLogo({
  dark,
  onComplete,
  onSkip,
  skipLabel,
  helloLabel,
  taglineLabel,
  freezeProgress = null,
  className,
}: ParticleLogoProps) {
  const reduceMotion = useReducedMotion();
  const containerRef = React.useRef<HTMLDivElement>(null);
  const canvasRef = React.useRef<HTMLCanvasElement>(null);
  const [rafActive, setRafActive] = React.useState(false);
  const [settled, setSettled] = React.useState(false);
  const [captionVisible, setCaptionVisible] = React.useState(false);
  const completeRef = React.useRef(onComplete);
  completeRef.current = onComplete;

  React.useEffect(() => {
    if (reduceMotion) {
      setRafActive(false);
      const timer = window.setTimeout(() => completeRef.current(), 850);
      return () => window.clearTimeout(timer);
    }

    const container = containerRef.current;
    const canvas = canvasRef.current;
    if (!container || !canvas) return;
    const ctx = canvas.getContext("2d");
    if (!ctx) {
      completeRef.current();
      return;
    }

    const rect = container.getBoundingClientRect();
    const area = Math.max(1, rect.width * rect.height);
    const count = Math.round(Math.min(1200, Math.max(920, area / 560)));
    const { particles, paletteStyles, colorCount } = buildParticles(count, dark);
    const arc = new Path2D(SKYPHONE_ARC_PATH);
    const gradient = createLogoGradient(ctx, dark);
    const buckets = Array.from({ length: colorCount * 2 }, () => [] as number[]);

    let width = Math.max(1, rect.width);
    let height = Math.max(1, rect.height);
    let dpr = Math.min(window.devicePixelRatio || 1, MAX_DPR);
    let rafId: number | null = null;
    let holdTimer: number | null = null;
    let disposed = false;
    let startTs: number | null = null;

    const resize = () => {
      const next = container.getBoundingClientRect();
      width = Math.max(1, next.width);
      height = Math.max(1, next.height);
      dpr = Math.min(window.devicePixelRatio || 1, MAX_DPR);
      canvas.width = Math.round(width * dpr);
      canvas.height = Math.round(height * dpr);
    };
    resize();

    const drawFrame = (progress: number) => {
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
      ctx.clearRect(0, 0, width, height);

      const symbolSize = Math.min(Math.min(width, height) * 0.38, 208);
      const scale = symbolSize / 100;
      const fill = smoothstep((progress - 0.73) / 0.23);
      const fadeIn = clamp01(progress / 0.07);

      ctx.save();
      ctx.translate(width / 2, height * 0.43);
      ctx.scale(scale, scale);
      ctx.rotate((14 * Math.PI) / 180);
      ctx.translate(-50, -50);

      if (fill > 0.001) {
        ctx.save();
        ctx.globalAlpha = fill;
        ctx.fillStyle = gradient;
        traceSymbol(ctx, arc);
        ctx.restore();
      }

      if (progress < 0.99) {
        for (let b = 0; b < buckets.length; b++) buckets[b].length = 0;
        let maxWeight = 0;

        for (let i = 0; i < particles.length; i++) {
          const p = particles[i];
          const t = clamp01((progress - p.lag) / p.dur);
          const inv = 1 - t;
          const spread = inv * inv;
          const fadeOut = p.linger
            ? 1 - clamp01((progress - 0.88) / 0.1)
            : 1 - fill;
          const baseAlpha = fadeIn * fadeOut;
          if (baseAlpha <= 0.025) continue;
          if (baseAlpha > maxWeight) maxWeight = baseAlpha;
          const alpha = baseAlpha * (0.68 + 0.32 * t);

          const x = p.tx + spread * (p.dx - t * p.dy);
          const y = p.ty + spread * (p.dy + t * p.dx);
          const colorMix = smoothstep((t - 0.42) / 0.52);
          const colorIdx = Math.round(p.startIdx + (p.targetIdx - p.startIdx) * colorMix);
          const tier = alpha > 0.84 * baseAlpha ? 1 : 0;
          buckets[colorIdx * 2 + tier].push(x, y, p.radius);
        }

        for (let c = 0; c < colorCount; c++) {
          ctx.fillStyle = paletteStyles[c];
          for (let tier = 0; tier < 2; tier++) {
            const list = buckets[c * 2 + tier];
            if (list.length === 0) continue;
            ctx.globalAlpha = Math.min(1, maxWeight * (tier === 1 ? 1 : 0.68));
            ctx.beginPath();
            for (let j = 0; j < list.length; j += 3) {
              const x = list[j];
              const y = list[j + 1];
              const r = list[j + 2];
              ctx.moveTo(x + r, y);
              ctx.arc(x, y, r, 0, Math.PI * 2);
            }
            ctx.fill();
          }
        }
        ctx.globalAlpha = 1;
      }
      ctx.restore();
    };

    const finish = () => {
      if (disposed) return;
      if (rafId !== null) {
        window.cancelAnimationFrame(rafId);
        rafId = null;
      }
      setRafActive(false);
      setSettled(true);
      drawFrame(1);
      particles.length = 0;
      holdTimer = window.setTimeout(() => {
        if (!disposed) completeRef.current();
      }, HOLD_AFTER_DONE_MS);
    };

    const tick = (ts: number) => {
      if (disposed) return;
      if (startTs === null) startTs = ts;
      const progress = clamp01((ts - startTs) / INTRO_DURATION_MS);
      drawFrame(progress);
      if (progress >= 0.56) setCaptionVisible(true);
      if (progress >= 1) {
        finish();
        return;
      }
      rafId = window.requestAnimationFrame(tick);
    };

    const observer = new ResizeObserver(() => {
      if (disposed) return;
      resize();
      if (freezeProgress !== null) {
        drawFrame(clamp01(freezeProgress));
      } else if (startTs !== null) {
        drawFrame(clamp01((performance.now() - startTs) / INTRO_DURATION_MS));
      }
    });
    observer.observe(container);

    if (freezeProgress !== null) {
      const p = clamp01(freezeProgress);
      drawFrame(p);
      setCaptionVisible(p >= 0.56);
      setSettled(p >= 1);
      setRafActive(false);
    } else {
      setRafActive(true);
      rafId = window.requestAnimationFrame(tick);
    }

    return () => {
      disposed = true;
      if (rafId !== null) window.cancelAnimationFrame(rafId);
      if (holdTimer !== null) window.clearTimeout(holdTimer);
      observer.disconnect();
      particles.length = 0;
      canvas.width = 0;
      canvas.height = 0;
    };
  }, [dark, reduceMotion, freezeProgress]);

  return (
    <div
      ref={containerRef}
      data-testid="particle-intro"
      data-raf-active={rafActive ? "true" : "false"}
      data-particle-state={reduceMotion ? "reduced" : settled ? "done" : "running"}
      onClick={onSkip}
      className={cn(
        "relative flex h-full w-full cursor-pointer flex-col items-center justify-center overflow-hidden bg-background select-none",
        className,
      )}
    >
      <div
        aria-hidden="true"
        className="pointer-events-none absolute inset-0 opacity-70 [background-image:radial-gradient(var(--hairline)_1px,transparent_1px)] [background-size:20px_20px] [mask-image:radial-gradient(ellipse_at_center,black_25%,transparent_72%)]"
      />

      {reduceMotion ? (
        <div className="pointer-events-none absolute left-1/2 top-[43%] flex h-[min(36vw,30vh,196px)] w-[min(36vw,30vh,196px)] -translate-x-1/2 -translate-y-1/2 items-center justify-center transition-opacity duration-200">
          <SkyphoneMark className="h-full w-full" />
        </div>
      ) : (
        <canvas
          ref={canvasRef}
          data-testid="particle-canvas"
          aria-label="skyphone"
          className="pointer-events-none absolute inset-0 h-full w-full"
        />
      )}

      <div
        className={cn(
          "pointer-events-none absolute inset-x-0 top-[calc(43%+124px)] flex flex-col items-center px-6 text-center transition-all duration-300 ease-out max-[680px]:top-[calc(43%+110px)]",
          captionVisible || reduceMotion
            ? "translate-y-0 opacity-100"
            : "translate-y-1.5 opacity-0",
        )}
      >
        <h1 className="text-[23px] font-semibold tracking-[-0.03em] text-foreground max-[680px]:text-[20px]">
          {helloLabel}
        </h1>
        <p className="mt-1.5 max-w-[440px] text-[12.5px] leading-relaxed text-muted-foreground">
          {taglineLabel}
        </p>
      </div>

      <button
        type="button"
        data-testid="skip-intro-btn"
        onClick={(e) => {
          e.stopPropagation();
          onSkip();
        }}
        className="no-drag absolute right-5 top-4 rounded-lg border border-border bg-card/85 px-3 py-1.5 text-[12px] font-medium text-muted-foreground shadow-sm backdrop-blur transition-colors duration-150 hover:bg-accent hover:text-foreground"
      >
        {skipLabel}
      </button>
    </div>
  );
}
