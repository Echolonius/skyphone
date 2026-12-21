import { Channel, invoke as tauriInvoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import type { DesktopState, PreviewLayout } from "./types";

export interface SkyphoneBridge {
  isMock: boolean;
  mockScenario: string | null;
  getState(): Promise<DesktopState>;
  onState(callback: (state: DesktopState) => void): Promise<() => void>;
  subscribeFrames(onFrame: (bytes: Uint8Array) => void): Promise<void>;
  invoke<T>(command: string, args?: Record<string, unknown>): Promise<T>;
}

function isTauriRuntime(): boolean {
  return typeof window !== "undefined" && "__TAURI_INTERNALS__" in window;
}

interface PreviewFixture {
  catalogs: Record<string, DesktopState["i18n"]>;
  scenarios: Record<string, Record<string, DesktopState>>;
}

export function fitPreviewLocal(
  boundsW: number,
  boundsH: number,
  streamW: number,
  streamH: number,
): PreviewLayout {
  const srcW = streamW > 0 ? streamW : 480;
  const srcH = streamH > 0 ? streamH : 1020;
  const ratio = (srcW + 14) / (srcH + 14);
  const availW = Math.max(120, boundsW - 28);
  const availH = Math.max(180, boundsH - 20);
  let h = Math.min(availH, 580);
  let w = h * ratio;
  if (w > availW) {
    w = availW;
    h = w / ratio;
  }
  return {
    width: Math.round(w * 100) / 100,
    height: Math.round(h * 100) / 100,
    aspect_ratio: ratio,
    is_landscape: ratio > 1,
  };
}

/** Monochrome showcase phone frame used only by the headless browser preview harness. */
export function mockPhoneSvg(landscape: boolean, locale: string): string {
  if (landscape) {
    return `<svg xmlns="http://www.w3.org/2000/svg" width="1006" height="480" viewBox="0 0 1006 480">
      <rect width="1006" height="480" fill="#FAFAFA"/>
      <rect x="36" y="28" width="934" height="424" rx="24" fill="#FFFFFF" stroke="#E4E4E7" stroke-width="2"/>
      <rect x="64" y="56" width="540" height="368" rx="18" fill="#09090B"/>
      <circle cx="334" cy="240" r="52" fill="#FFFFFF" fill-opacity="0.12"/>
      <path d="M320 214l42 26-42 26z" fill="#FFFFFF"/>
      <text x="636" y="108" fill="#71717A" font-family="-apple-system,sans-serif" font-size="15" font-weight="600" letter-spacing="2">NOW PLAYING</text>
      <text x="636" y="152" fill="#09090B" font-family="-apple-system,sans-serif" font-size="30" font-weight="700">Monochrome</text>
      <text x="636" y="186" fill="#52525B" font-family="-apple-system,sans-serif" font-size="17">Landscape · 1006 × 480 · ${locale}</text>
      <rect x="636" y="238" width="290" height="6" rx="3" fill="#E4E4E7"/>
      <rect x="636" y="238" width="174" height="6" rx="3" fill="#09090B"/>
      <text x="636" y="274" fill="#71717A" font-family="-apple-system,sans-serif" font-size="14">02:14</text>
      <text x="880" y="274" fill="#71717A" font-family="-apple-system,sans-serif" font-size="14">04:02</text>
    </svg>`;
  }
  return `<svg xmlns="http://www.w3.org/2000/svg" width="480" height="1006" viewBox="0 0 480 1006">
    <rect width="480" height="1006" fill="#FAFAFA"/>
    <circle cx="400" cy="160" r="180" fill="#F4F4F5"/>
    <text x="44" y="46" fill="#09090B" font-family="-apple-system,sans-serif" font-size="21" font-weight="700">09:41</text>
    <g fill="#09090B" opacity="0.85">
      <rect x="362" y="28" width="24" height="12" rx="3"/>
      <rect x="394" y="25" width="36" height="18" rx="5" fill="none" stroke="#09090B" stroke-width="2"/>
      <rect x="398" y="29" width="24" height="10" rx="2"/>
    </g>
    <text x="40" y="142" fill="#71717A" font-family="-apple-system,sans-serif" font-size="20" font-weight="500">Monday, December 21</text>
    <text x="36" y="236" fill="#09090B" font-family="-apple-system,sans-serif" font-size="96" font-weight="300" letter-spacing="-3">09:41</text>
    <rect x="32" y="284" width="416" height="124" rx="28" fill="#09090B"/>
    <circle cx="80" cy="336" r="20" fill="#FFFFFF" fill-opacity="0.16"/>
    <path d="M80 324c.5 5.8 4.2 9.5 10 10-5.8.5-9.5 4.2-10 10-.5-5.8-4.2-9.5-10-10 5.8-.5 9.5-4.2 10-10z" fill="#FFFFFF"/>
    <text x="114" y="334" fill="#FFFFFF" font-family="-apple-system,sans-serif" font-size="20" font-weight="600">Skydive</text>
    <text x="114" y="364" fill="#A1A1AA" font-family="-apple-system,sans-serif" font-size="16">Voice or text in, millisecond touch out</text>
    <rect x="56" y="386" width="132" height="5" rx="2.5" fill="#FFFFFF" fill-opacity="0.5"/>
    <g font-family="-apple-system,sans-serif" font-size="15" fill="#09090B" text-anchor="middle">
      <rect x="46" y="462" width="76" height="76" rx="19" fill="#18181B"/>
      <path d="M68 490 h28 a8 8 0 0 1 0 16 h-16 l-10 8 v-8 h-2 a8 8 0 0 1 0-16z" fill="#FFFFFF"/>
      <text x="84" y="564">Messages</text>
      <rect x="150" y="462" width="76" height="76" rx="19" fill="#FFFFFF" stroke="#E4E4E7" stroke-width="2"/>
      <circle cx="188" cy="500" r="17" fill="none" stroke="#09090B" stroke-width="3.5"/>
      <path d="M188 489v11l7 5" stroke="#09090B" stroke-width="3.5" stroke-linecap="round" fill="none"/>
      <text x="188" y="564">Clock</text>
      <rect x="254" y="462" width="76" height="76" rx="19" fill="#FFFFFF" stroke="#E4E4E7" stroke-width="2"/>
      <circle cx="292" cy="500" r="15" fill="none" stroke="#52525B" stroke-width="5" stroke-dasharray="7 4"/>
      <text x="292" y="564">Settings</text>
      <rect x="358" y="462" width="76" height="76" rx="19" fill="#E4E4E7"/>
      <rect x="374" y="488" width="44" height="28" rx="6" fill="none" stroke="#09090B" stroke-width="3"/>
      <circle cx="396" cy="502" r="7" fill="#09090B"/>
      <text x="396" y="564">Camera</text>
      <rect x="46" y="602" width="76" height="76" rx="19" fill="#FFFFFF" stroke="#E4E4E7" stroke-width="2"/>
      <circle cx="84" cy="640" r="16" fill="none" stroke="#09090B" stroke-width="3"/>
      <text x="84" y="704">Photos</text>
      <rect x="150" y="602" width="76" height="76" rx="19" fill="#09090B"/>
      <path d="M174 646l14-28 14 28z" fill="#FFFFFF"/>
      <text x="188" y="704">Music</text>
      <rect x="254" y="602" width="76" height="76" rx="19" fill="#FFFFFF" stroke="#E4E4E7" stroke-width="2"/>
      <path d="M272 634h40M272 646h28" stroke="#09090B" stroke-width="4" stroke-linecap="round"/>
      <text x="292" y="704">Notes</text>
      <rect x="358" y="602" width="76" height="76" rx="19" fill="#FFFFFF" stroke="#E4E4E7" stroke-width="2"/>
      <circle cx="396" cy="640" r="16" fill="#18181B"/>
      <text x="396" y="704">Maps</text>
    </g>
    <rect x="40" y="874" width="400" height="92" rx="28" fill="#FFFFFF" stroke="#E4E4E7" stroke-width="2"/>
    <circle cx="102" cy="920" r="24" fill="#09090B"/>
    <circle cx="188" cy="920" r="24" fill="#52525B"/>
    <circle cx="274" cy="920" r="24" fill="#A1A1AA"/>
    <circle cx="360" cy="920" r="24" fill="#E4E4E7"/>
    <rect x="180" y="986" width="120" height="5" rx="2.5" fill="#09090B" fill-opacity="0.55"/>
  </svg>`;
}

async function svgToJpegBytes(svg: string, width: number, height: number): Promise<Uint8Array> {
  const img = new Image();
  img.src = `data:image/svg+xml;charset=utf-8,${encodeURIComponent(svg)}`;
  await new Promise<void>((resolve, reject) => {
    img.onload = () => resolve();
    img.onerror = () => reject(new Error("mock frame load failed"));
  });
  const offscreen = document.createElement("canvas");
  offscreen.width = width;
  offscreen.height = height;
  const ctx = offscreen.getContext("2d")!;
  ctx.drawImage(img, 0, 0);
  const blob = await new Promise<Blob>((resolve) =>
    offscreen.toBlob((b) => resolve(b!), "image/jpeg", 0.9),
  );
  return new Uint8Array(await blob.arrayBuffer());
}

export function createBridge(): SkyphoneBridge {
  const params = new URLSearchParams(window.location.search);
  const mockAllowed = import.meta.env.DEV || import.meta.env.VITE_ENABLE_MOCK === "1";
  const requestedMock = mockAllowed ? params.get("mock") : null;
  if (isTauriRuntime() || !mockAllowed) {
    return {
      isMock: false,
      mockScenario: null,
      async getState() {
        return tauriInvoke<DesktopState>("get_state");
      },
      async onState(callback) {
        return listen<DesktopState>("skyphone://state", (event) => callback(event.payload));
      },
      async subscribeFrames(onFrame) {
        const channel = new Channel<ArrayBuffer | Uint8Array | number[]>();
        channel.onmessage = (buf) => {
          const bytes =
            buf instanceof Uint8Array
              ? buf
              : buf instanceof ArrayBuffer
                ? new Uint8Array(buf)
                : new Uint8Array(buf);
          onFrame(bytes);
        };
        await tauriInvoke("subscribe_frames", { channel });
      },
      invoke<T>(command: string, args: Record<string, unknown> = {}) {
        return tauriInvoke<T>(command, args);
      },
    };
  }

  let fixturePromise: Promise<PreviewFixture> | null = null;
  const loadFixture = () => {
    if (!import.meta.env.DEV && import.meta.env.VITE_ENABLE_MOCK !== "1") {
      return Promise.reject(new Error("Mock fixture disabled in production build"));
    }
    fixturePromise ??= import("./rust-preview-fixture.json").then(
      (mod) => mod.default as unknown as PreviewFixture,
    );
    return fixturePromise;
  };

  let scenario = requestedMock || "signed_out";
  let locale = params.get("lang") || "en";
  let theme = params.get("theme") || "light";
  let state: DesktopState | null = null;
  const listeners = new Set<(s: DesktopState) => void>();
  let frameSink: ((bytes: Uint8Array) => void) | null = null;

  const resolveState = async (): Promise<DesktopState> => {
    const fixture = await loadFixture();
    const byLocale = fixture.scenarios[locale] || fixture.scenarios.en;
    const base = structuredClone(byLocale[scenario] || byLocale.signed_out);
    base.snapshot.preferences.theme = theme;
    base.view.settings.theme = theme;
    return base;
  };

  const emit = (next: DesktopState) => {
    state = next;
    for (const cb of listeners) cb(next);
    if (frameSink) {
      const active = next.snapshot.active_device;
      if (active && (next.view.is_live || next.view.is_preview_only)) {
        void svgToJpegBytes(
          mockPhoneSvg(active.width > active.height, locale),
          active.width || 480,
          active.height || 1056,
        ).then((bytes) => frameSink?.(bytes));
      }
    }
  };

  return {
    isMock: true,
    mockScenario: scenario,
    async getState() {
      state ??= await resolveState();
      return state;
    },
    async onState(callback) {
      listeners.add(callback);
      return () => listeners.delete(callback);
    },
    async subscribeFrames(onFrame) {
      frameSink = onFrame;
      if (
        state?.snapshot.active_device &&
        (state.view.is_live || state.view.is_preview_only)
      ) {
        const dev = state.snapshot.active_device;
        const bytes = await svgToJpegBytes(
          mockPhoneSvg(dev.width > dev.height, locale),
          dev.width || 480,
          dev.height || 1056,
        );
        onFrame(bytes);
      }
    },
    async invoke<T>(command: string, args: Record<string, unknown> = {}): Promise<T> {
      if (!state) state = await resolveState();
      switch (command) {
        case "set_locale": {
          const nextLang = (args.locale as string | null) || "en";
          locale = nextLang === "system" ? "en" : nextLang;
          emit(await resolveState());
          return state as T;
        }
        case "set_theme": {
          theme = String(args.theme || "light");
          emit(await resolveState());
          return state as T;
        }
        case "update_preferences": {
          const prefs = args.prefs as DesktopState["snapshot"]["preferences"];
          if (prefs.language) locale = prefs.language;
          if (prefs.theme) theme = prefs.theme;
          const next = await resolveState();
          next.snapshot.preferences = { ...prefs, language: locale, theme };
          next.view.settings = {
            ...next.view.settings,
            speed: prefs.speed,
            reasoning: prefs.reasoning,
            mic: prefs.mic,
            auto_connect: prefs.auto_connect,
            theme,
            language: locale,
          };
          emit(next);
          return state as T;
        }
        case "select_device": {
          const nextId = (args.deviceId as string) || null;
          state.snapshot.selected_device = nextId;
          if (!state.snapshot.auth.signed_in && nextId && state.view.can_preview) {
            scenario = "signed_out_preview";
            const next = await resolveState();
            next.snapshot.selected_device = nextId;
            emit(next);
            return undefined as T;
          }
          for (const d of state.view.onboarding.devices) {
            d.is_selected = d.id === state.snapshot.selected_device;
          }
          emit(state);
          return undefined as T;
        }
        case "connect_device": {
          if (!state?.snapshot.auth.signed_in) {
            scenario = "signed_out_preview";
          } else {
            scenario = state?.snapshot.phase === "preview_only" ? "connecting" : "connected";
          }
          emit(await resolveState());
          return undefined as T;
        }
        case "disconnect_device": {
          scenario = state?.snapshot.auth.signed_in ? "devices" : "signed_out_devices";
          emit(await resolveState());
          return undefined as T;
        }
        case "send_instruction": {
          scenario = "acting";
          const next = await resolveState();
          if (args.text) {
            next.snapshot.current_instruction = String(args.text);
            next.view.session.current_instruction = String(args.text);
          }
          emit(next);
          return undefined as T;
        }
        case "set_voice": {
          scenario = args.enabled ? "voice" : "connected";
          emit(await resolveState());
          return undefined as T;
        }
        case "start_oauth": {
          scenario = state?.view.is_preview_only && !state?.snapshot.auth.signed_in
            ? "signed_out_preview"
            : "waiting";
          emit(await resolveState());
          return "https://chatgpt.com" as T;
        }
        case "cancel_oauth":
        case "logout": {
          scenario = "signed_out";
          emit(await resolveState());
          return undefined as T;
        }
        case "refresh_devices": {
          state.snapshot.refreshing = true;
          state.view.onboarding.refreshing = true;
          emit(state);
          await new Promise((r) => setTimeout(r, 180));
          state.snapshot.refreshing = false;
          state.view.onboarding.refreshing = false;
          emit(state);
          return undefined as T;
        }
        case "fit_preview_frame": {
          return fitPreviewLocal(
            Number(args.boundsW ?? args.bounds_w ?? 400),
            Number(args.boundsH ?? args.bounds_h ?? 600),
            Number(args.streamW ?? args.stream_w ?? 480),
            Number(args.streamH ?? args.stream_h ?? 1020),
          ) as T;
        }
        default:
          return undefined as T;
      }
    },
  };
}
