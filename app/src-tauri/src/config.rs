use std::fs;
use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};
use skyphone::cli::MicSource;
use skyphone::i18n::resolve_locale;

use crate::error::{invalid_value_error, AppError};

fn default_mic() -> String {
    "computer".to_owned()
}

fn default_theme() -> String {
    "system".to_owned()
}

/// Persisted user preferences owned by the Rust core (`~/.skyphone/config.json`).
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct Preferences {
    pub speed: String,
    pub reasoning: String,
    pub auto_connect: bool,
    #[serde(default = "default_mic")]
    pub mic: String,
    /// `None` or `"system"` follows the OS locale; otherwise a supported locale code.
    #[serde(default)]
    pub language: Option<String>,
    #[serde(default = "default_theme")]
    pub theme: String,
    /// `false` for fresh installs and legacy configs so the particle intro + guide shows once.
    #[serde(default)]
    pub onboarding_completed: bool,
}

impl Default for Preferences {
    fn default() -> Self {
        Self {
            speed: "default".to_owned(),
            reasoning: "low".to_owned(),
            auto_connect: true,
            mic: default_mic(),
            language: None,
            theme: default_theme(),
            onboarding_completed: false,
        }
    }
}

impl Preferences {
    pub fn validate(mut self) -> Result<Self, AppError> {
        match self.speed.as_str() {
            "default" | "ultrafast" => {}
            other => return Err(invalid_value_error("invalid_speed", other)),
        }
        match self.reasoning.as_str() {
            "low" | "medium" | "high" | "xhigh" => {}
            other => return Err(invalid_value_error("invalid_reasoning", other)),
        }
        let mic = MicSource::parse_opt(&self.mic)
            .ok_or_else(|| invalid_value_error("invalid_mic", &self.mic))?;
        self.mic = mic.as_str().to_owned();
        match self.theme.as_str() {
            "system" | "light" | "dark" => {}
            other => return Err(invalid_value_error("invalid_theme", other)),
        }
        if let Some(lang) = self.language.take() {
            let trimmed = lang.trim();
            if trimmed.is_empty() || trimmed.eq_ignore_ascii_case("system") {
                self.language = None;
            } else if let Some(code) = resolve_locale(trimmed) {
                self.language = Some(code.to_owned());
            } else {
                return Err(invalid_value_error("invalid_language", &lang));
            }
        }
        Ok(self)
    }
}

pub fn default_config_path() -> PathBuf {
    if let Ok(p) = std::env::var("SKYPHONE_CONFIG_FILE") {
        if !p.trim().is_empty() {
            return PathBuf::from(p);
        }
    }
    skyphone::auth::skyphone_auth_dir()
        .unwrap_or_else(|_| PathBuf::from(".skyphone"))
        .join("config.json")
}

pub fn load_preferences(path: &Path) -> Preferences {
    let Ok(raw) = fs::read_to_string(path) else {
        return Preferences::default();
    };
    serde_json::from_str::<Preferences>(&raw)
        .ok()
        .and_then(|p| p.validate().ok())
        .unwrap_or_default()
}

pub fn save_preferences(path: &Path, prefs: &Preferences) -> Result<(), AppError> {
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent).map_err(|_| AppError::new("config_save_failed"))?;
    }
    let payload =
        serde_json::to_vec_pretty(prefs).map_err(|_| AppError::new("config_save_failed"))?;
    let tmp = path.with_extension("json.tmp");
    fs::write(&tmp, payload).map_err(|_| AppError::new("config_save_failed"))?;
    fs::rename(&tmp, path).map_err(|_| AppError::new("config_save_failed"))?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn validates_preferences_and_normalizes_locale() {
        let ok = Preferences {
            speed: "ultrafast".into(),
            reasoning: "high".into(),
            auto_connect: false,
            mic: "phone".into(),
            language: Some("zh-Hans-CN".into()),
            theme: "dark".into(),
            onboarding_completed: false,
        }
        .validate()
        .unwrap();
        assert_eq!(ok.language.as_deref(), Some("zh"));

        assert_eq!(
            Preferences {
                theme: "blue".into(),
                ..Preferences::default()
            }
            .validate()
            .unwrap_err()
            .code,
            "invalid_theme"
        );
        assert_eq!(
            Preferences {
                language: Some("tlh".into()),
                ..Preferences::default()
            }
            .validate()
            .unwrap_err()
            .code,
            "invalid_language"
        );
        assert_eq!(
            Preferences {
                speed: "warp".into(),
                ..Preferences::default()
            }
            .validate()
            .unwrap_err()
            .code,
            "invalid_speed"
        );
    }

    #[test]
    fn round_trips_preferences_on_disk_and_recovers_from_corrupt_file() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("nested/config.json");
        let prefs = Preferences {
            language: Some("de".into()),
            theme: "dark".into(),
            reasoning: "medium".into(),
            ..Preferences::default()
        };
        save_preferences(&path, &prefs).unwrap();
        assert_eq!(load_preferences(&path), prefs);

        fs::write(&path, "{not-json").unwrap();
        assert_eq!(load_preferences(&path), Preferences::default());
    }

    #[test]
    fn onboarding_completed_defaults_false_for_fresh_and_legacy_configs() {
        let dir = tempfile::tempdir().unwrap();
        let missing = dir.path().join("missing/config.json");
        assert!(!load_preferences(&missing).onboarding_completed);

        let legacy = dir.path().join("legacy/config.json");
        fs::create_dir_all(legacy.parent().unwrap()).unwrap();
        fs::write(
            &legacy,
            r#"{"speed":"ultrafast","reasoning":"high","auto_connect":false,"mic":"phone","language":"zh","theme":"dark"}"#,
        )
        .unwrap();
        let migrated = load_preferences(&legacy);
        assert!(!migrated.onboarding_completed);
        assert_eq!(migrated.speed, "ultrafast");
        assert_eq!(migrated.theme, "dark");

        let completed = Preferences {
            onboarding_completed: true,
            ..migrated
        };
        save_preferences(&legacy, &completed).unwrap();
        let reloaded = load_preferences(&legacy);
        assert!(reloaded.onboarding_completed);
        assert_eq!(reloaded, completed);
    }
}
