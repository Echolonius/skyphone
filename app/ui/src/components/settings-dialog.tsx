import { Check, ChevronDown, ChevronRight, Globe, LogOut, RotateCcw } from "lucide-react";
import { AnimatedTabs } from "@/components/motion/animated-tabs";
import { Badge } from "@/components/ui/badge";
import logoUrl from "../../assets/logo.svg?url";
import { Button } from "@/components/ui/button";
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog";
import {
  DropdownMenu,
  DropdownMenuCheckboxItem,
  DropdownMenuContent,
  DropdownMenuSeparator,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu";
import { Switch } from "@/components/ui/switch";
import { Tooltip, TooltipContent, TooltipTrigger } from "@/components/ui/tooltip";
import { translate } from "@/lib/i18n";
import type { DesktopState, Preferences } from "@/lib/types";

interface SettingsDialogProps {
  state: DesktopState;
  open: boolean;
  onOpenChange: (open: boolean) => void;
  onUpdatePreferences: (patch: Partial<Preferences>) => void;
  onSetLocale: (locale: string | null) => void;
  onLogout: () => void;
  onReplayGuide: () => void;
}

export function SettingsDialog({
  state,
  open,
  onOpenChange,
  onUpdatePreferences,
  onSetLocale,
  onLogout,
  onReplayGuide,
}: SettingsDialogProps) {
  const { settings } = state.view;
  const { i18n } = state;
  const t = (key: string) => translate(i18n, key);
  const currentLocale =
    i18n.locales.find((l) => l.code === i18n.locale)?.native_name || "English";

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent id="settings-popover" closeLabel={t("toolbar.close")}>
        <DialogHeader>
          <DialogTitle>{t("settings.title")}</DialogTitle>
          <DialogDescription className="sr-only">{t("settings.title")}</DialogDescription>
        </DialogHeader>

        <div className="settings-scroll min-h-0 flex-1 space-y-4 overflow-y-auto px-4 py-3.5">
          <section className="space-y-3">
            <h3 className="text-[10.5px] font-semibold uppercase tracking-wider text-muted-foreground">
              {t("settings.appearance")}
            </h3>
            <div className="grid grid-cols-1 gap-3 min-[360px]:grid-cols-2">
              <div className="min-w-0 space-y-1.5">
                <span className="block text-[12px] font-medium text-foreground">
                  {t("settings.theme")}
                </span>
                <AnimatedTabs
                  id="theme-segment"
                  ariaLabel={t("settings.theme")}
                  value={settings.theme}
                  onChange={(v) => onUpdatePreferences({ theme: v })}
                  options={[
                    { value: "system", label: t("settings.themeOptions.system") },
                    { value: "light", label: t("settings.themeOptions.light") },
                    { value: "dark", label: t("settings.themeOptions.dark") },
                  ]}
                />
              </div>

              <div className="min-w-0 space-y-1.5">
                <span className="block text-[12px] font-medium text-foreground">
                  {t("settings.language")}
                </span>
                <DropdownMenu>
                  <DropdownMenuTrigger asChild>
                    <button
                      id="settings-language-trigger"
                      type="button"
                      className="flex h-8 w-full min-w-0 items-center justify-between gap-1.5 rounded-lg border border-border bg-card px-2.5 text-[12px] font-medium text-foreground shadow-sm transition-colors hover:bg-accent"
                    >
                      <span className="flex min-w-0 items-center gap-1.5">
                        <Globe className="h-3.5 w-3.5 shrink-0 text-muted-foreground" />
                        <span className="truncate">
                          {settings.language
                            ? currentLocale
                            : translate(i18n, "settings.languageAuto", {
                                language: currentLocale,
                              })}
                        </span>
                      </span>
                      <ChevronDown className="h-3 w-3 shrink-0 text-muted-foreground" />
                    </button>
                  </DropdownMenuTrigger>
                  <DropdownMenuContent align="start" className="w-56">
                    <DropdownMenuCheckboxItem
                      checked={!settings.language}
                      onCheckedChange={() => onSetLocale(null)}
                    >
                      {translate(i18n, "settings.languageAuto", { language: currentLocale })}
                    </DropdownMenuCheckboxItem>
                    <DropdownMenuSeparator />
                    {i18n.locales.map((loc) => (
                      <DropdownMenuCheckboxItem
                        key={loc.code}
                        lang={loc.bcp47}
                        checked={settings.language === loc.code}
                        onCheckedChange={() => onSetLocale(loc.code)}
                      >
                        <span className="flex w-full items-center justify-between gap-2">
                          <span>{loc.native_name}</span>
                          {settings.language === loc.code && <Check className="h-3 w-3" />}
                        </span>
                      </DropdownMenuCheckboxItem>
                    ))}
                  </DropdownMenuContent>
                </DropdownMenu>
              </div>
            </div>
          </section>

          <section className="space-y-3 border-t border-border pt-3">
            <h3 className="text-[10.5px] font-semibold uppercase tracking-wider text-muted-foreground">
              {t("settings.sessionSection")}
            </h3>

            <div className="space-y-1.5">
              <span className="block text-[12px] font-medium text-foreground">
                {t("settings.speedTier")}
              </span>
              <AnimatedTabs
                id="speed-segment"
                ariaLabel={t("settings.speedTier")}
                value={settings.speed}
                onChange={(v) => onUpdatePreferences({ speed: v })}
                options={[
                  { value: "default", label: t("settings.speed.default") },
                  { value: "ultrafast", label: t("settings.speed.ultrafast") },
                ]}
              />
              <p className="text-[11px] leading-relaxed text-muted-foreground">
                {settings.speed_hint}
              </p>
            </div>

            <div className="space-y-1.5">
              <span className="block text-[12px] font-medium text-foreground">
                {t("settings.reasoning")}
              </span>
              <AnimatedTabs
                id="reasoning-segment"
                ariaLabel={t("settings.reasoning")}
                value={settings.reasoning}
                onChange={(v) => onUpdatePreferences({ reasoning: v })}
                options={[
                  { value: "low", label: t("settings.reasoningOptions.low") },
                  { value: "medium", label: t("settings.reasoningOptions.medium") },
                  { value: "high", label: t("settings.reasoningOptions.high") },
                  { value: "xhigh", label: t("settings.reasoningOptions.xhigh") },
                ]}
              />
            </div>

            <div className="space-y-1.5">
              <span className="block text-[12px] font-medium text-foreground">
                {t("settings.micSource")}
              </span>
              <AnimatedTabs
                id="mic-segment"
                ariaLabel={t("settings.micSource")}
                value={settings.mic}
                onChange={(v) => onUpdatePreferences({ mic: v })}
                options={[
                  { value: "computer", label: t("composer.mic.computer") },
                  {
                    value: "phone",
                    label: t("composer.mic.phone"),
                    disabled: settings.phone_mic_disabled,
                    title: settings.phone_mic_disabled ? t("settings.micIosDisabled") : undefined,
                  },
                ]}
              />
              <p className="text-[11px] leading-relaxed text-muted-foreground">{settings.mic_hint}</p>
            </div>

            <label className="flex cursor-pointer items-center justify-between gap-3 pt-0.5 text-[12px] font-medium text-foreground">
              <span>{t("settings.autoConnect")}</span>
              <Switch
                id="autoconnect-toggle"
                checked={settings.auto_connect}
                onCheckedChange={(checked) => onUpdatePreferences({ auto_connect: checked })}
              />
            </label>
          </section>

          <section className="border-t border-border pt-3">
            <button
              id="replay-guide-btn"
              type="button"
              onClick={onReplayGuide}
              className="flex w-full items-center justify-between gap-3 rounded-xl border border-border bg-secondary/40 px-3 py-2.5 text-left transition-colors duration-150 hover:bg-accent"
            >
              <span className="flex min-w-0 items-center gap-2.5">
                <span className="flex h-7 w-7 shrink-0 items-center justify-center rounded-lg border border-border bg-card text-foreground">
                  <RotateCcw className="h-3.5 w-3.5" />
                </span>
                <span className="min-w-0">
                  <span className="block text-[12px] font-medium text-foreground">
                    {t("settings.replayGuide")}
                  </span>
                  <span className="mt-0.5 block text-[10.5px] leading-snug text-muted-foreground">
                    {t("settings.replayGuideHint")}
                  </span>
                </span>
              </span>
              <ChevronRight className="h-3.5 w-3.5 shrink-0 text-muted-foreground" />
            </button>
          </section>

          {settings.signed_in && (
            <section className="space-y-2 border-t border-border pt-3">
              <h3 className="text-[10.5px] font-semibold uppercase tracking-wider text-muted-foreground">
                {t("settings.accountSection")}
              </h3>
              <div className="flex items-center gap-2.5 rounded-xl border border-border bg-secondary/45 p-2.5">
                <span className="flex h-7 w-7 shrink-0 items-center justify-center rounded-full bg-zinc-900 text-[11px] font-semibold text-white dark:bg-zinc-100 dark:text-zinc-950">
                  {settings.initial}
                </span>
                <div className="min-w-0 flex-1">
                  <div className="truncate text-[12px] font-medium text-foreground">
                    {settings.email}
                  </div>
                  <div className="truncate text-[10.5px] text-muted-foreground">
                    {settings.expiry}
                  </div>
                </div>
                <Badge variant={settings.unpaid ? "warning" : "secondary"} className="shrink-0">
                  {settings.plan_label}
                </Badge>
                <Tooltip>
                  <TooltipTrigger asChild>
                    <Button
                      id="logout-btn"
                      variant="outline"
                      size="sm"
                      onClick={onLogout}
                      className="shrink-0 gap-1 text-danger"
                    >
                      <LogOut className="h-3 w-3" />
                      <span className="hidden min-[360px]:inline">{t("settings.signOut")}</span>
                    </Button>
                  </TooltipTrigger>
                  <TooltipContent>{t("settings.signOut")}</TooltipContent>
                </Tooltip>
              </div>
            </section>
          )}
        </div>

        <div className="flex shrink-0 items-center justify-center gap-2 border-t border-border bg-secondary/35 px-4 py-2 text-[10.5px] text-muted-foreground">
          <img
            src={logoUrl}
            alt=""
            width={14}
            height={14}
            draggable={false}
            className="h-3.5 w-3.5 shrink-0 rounded-[3px] object-contain"
          />
          <span className="truncate">
            {translate(i18n, "app.about", { version: __SKYPHONE_VERSION__ })}
          </span>
        </div>
      </DialogContent>
    </Dialog>
  );
}
