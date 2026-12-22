use serde::Serialize;
use std::collections::BTreeMap;

#[derive(Clone, Debug, PartialEq, Eq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum Support {
    Available,
    Degraded,
    RequiresComponent,
    Unavailable,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize)]
pub struct Capability {
    pub state: Support,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub reason: Option<String>,
}

impl Capability {
    fn available() -> Self {
        Self {
            state: Support::Available,
            reason: None,
        }
    }

    fn degraded(reason: &str) -> Self {
        Self {
            state: Support::Degraded,
            reason: Some(reason.into()),
        }
    }

    fn requires(reason: &str) -> Self {
        Self {
            state: Support::RequiresComponent,
            reason: Some(reason.into()),
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize)]
pub struct CapabilitySet {
    pub platform: String,
    pub backend: String,
    pub containers: BTreeMap<String, Capability>,
    pub codecs: BTreeMap<String, Capability>,
    pub dsp: BTreeMap<String, Capability>,
    pub subtitles: BTreeMap<String, Capability>,
    pub images: BTreeMap<String, Capability>,
    pub documents: BTreeMap<String, Capability>,
    pub handoff: BTreeMap<String, Capability>,
    pub features: BTreeMap<String, Capability>,
}

fn formats(names: &[&str]) -> BTreeMap<String, Capability> {
    names
        .iter()
        .map(|name| ((*name).into(), Capability::available()))
        .collect()
}

pub fn capabilities(platform: &str, backend: &str) -> Option<CapabilitySet> {
    let native = matches!(platform, "windows" | "android" | "plugin");
    let web = platform == "web";
    let supported_backend = match platform {
        "windows" | "plugin" => matches!(backend, "system" | "media-foundation" | "native"),
        "android" => matches!(backend, "system" | "media-codec" | "native"),
        "web" => matches!(backend, "html-media" | "webcodecs"),
        _ => false,
    };
    if !(native || web) || !supported_backend {
        return None;
    }
    let advanced = backend == "webcodecs";
    let image_names: &[&str] = &[
        "jpeg", "png", "webp", "gif", "jxl", "avif", "heif", "tiff", "bmp", "ico",
    ];
    let mut images = formats(image_names);
    if web {
        images.insert(
            "raw-preview".into(),
            Capability::requires("prévia embutida por conversor local assistido"),
        );
        images.insert(
            "psd-composite".into(),
            Capability::requires("decodificador PSD composto"),
        );
        images.insert("svg-sanitized".into(), Capability::available());
    } else {
        images.insert(
            "raw-preview".into(),
            Capability::degraded("usa a prévia embutida quando o decoder do sistema a oferece"),
        );
        images.insert(
            "psd-composite".into(),
            Capability::degraded("somente a imagem composta, sem editar camadas"),
        );
        images.insert("svg-sanitized".into(), Capability::available());
    }
    let mut features = formats(&[
        "seek",
        "queue",
        "local-metrics",
        "remote-http",
        "remote-https",
        "diagnostic-export",
    ]);
    features.insert(
        "pitch-independent".into(),
        if advanced || platform == "windows" || platform == "plugin" {
            Capability::available()
        } else if platform == "android" {
            Capability::degraded("depende dos modos de PlaybackParams do aparelho")
        } else {
            Capability::requires("modo WebCodecs e AudioWorklet")
        },
    );
    features.insert(
        "hardware-decode".into(),
        if advanced {
            Capability::degraded(
                "o navegador decide; informado somente quando a API expõe o backend",
            )
        } else if web {
            Capability::degraded("o navegador decide sem expor o driver")
        } else {
            Capability::degraded("o sistema escolhe por codec e aparelho")
        },
    );
    features.insert(
        "picture-in-picture".into(),
        if native {
            Capability::available()
        } else {
            Capability::degraded("depende do navegador e da PWA")
        },
    );
    features.insert(
        "output-device".into(),
        if native {
            Capability::available()
        } else {
            Capability::degraded("somente em navegadores com setSinkId")
        },
    );
    features.insert("capture-png".into(), Capability::available());
    features.insert(
        "capture-jxl".into(),
        if native {
            Capability::requires("codificador libjxl disponível")
        } else {
            Capability::requires("codificador JPEG XL no worker")
        },
    );

    Some(CapabilitySet {
        platform: platform.into(),
        backend: backend.into(),
        containers: formats(&[
            "mp4", "mov", "mkv", "webm", "wav", "flac", "mp3", "aac", "ogg", "aiff",
        ]),
        codecs: formats(&[
            "h264", "vp8", "vp9", "av1", "aac", "opus", "mp3", "flac", "pcm",
        ]),
        dsp: formats(&["tempo", "gain", "balance", "eq-10", "peak-protection"]),
        subtitles: formats(&["srt", "vtt", "ass", "ssa", "ttml", "embedded-text"]),
        images,
        documents: formats(&[
            "txt", "pdf", "rtf", "docx", "xlsx", "pptx", "odt", "ods", "odp", "epub",
        ]),
        handoff: formats(&[
            "converter",
            "image-editor",
            "video-studio",
            "music-studio",
            "return-to-player",
        ]),
        features,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reports_the_real_backend_without_claiming_hardware() {
        let web = capabilities("web", "html-media").unwrap();
        assert_eq!(web.features["hardware-decode"].state, Support::Degraded);
        assert_eq!(
            web.features["pitch-independent"].state,
            Support::RequiresComponent
        );
        assert!(capabilities("web", "gstreamer").is_none());
        assert!(capabilities("linux", "system").is_none());
        assert_eq!(
            capabilities("android", "media-codec").unwrap().images["jxl"].state,
            Support::Available
        );
    }
}
