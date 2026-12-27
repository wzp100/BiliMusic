//! Native launchers and the Apple accent catalog are build outputs. Keep
//! density, alpha and point-to-pixel conventions out of the application UI.
use super::write_json;
use anyhow::{ensure, Context, Result};
use image::{imageops, DynamicImage, ImageFormat, Rgb, RgbImage, RgbaImage};
use serde_json::{json, Value};
use std::{collections::BTreeMap, fs, io::Cursor, path::Path};

fn color(tokens: &Value, name: &str) -> Result<[u8; 3]> {
    let text = tokens["color"][name]
        .as_str()
        .and_then(|s| s.strip_prefix('#'))
        .context("missing icon color")?;
    ensure!(text.len() == 6 && text.is_ascii(), "invalid icon color");
    let [_, r, g, b] = u32::from_str_radix(text, 16)?.to_be_bytes();
    Ok([r, g, b])
}

fn accent([r, g, b]: [u8; 3]) -> Value {
    let component = |n: u8| format!("{:.6}", f64::from(n) / 255.0);
    json!({"idiom": "universal", "color": {"color-space": "srgb", "components": {
        "red":component(r), "green":component(g), "blue":component(b), "alpha":"1.000000"
    }}})
}

fn opaque(image: &RgbaImage, background: [u8; 3]) -> RgbImage {
    RgbImage::from_fn(image.width(), image.height(), |x, y| {
        let pixel = image.get_pixel(x, y);
        let a = u32::from(pixel[3]);
        Rgb(std::array::from_fn(|i| {
            ((u32::from(pixel[i]) * a + u32::from(background[i]) * (255 - a) + 127) / 255) as u8
        }))
    })
}

struct Icons {
    levels: BTreeMap<u32, RgbaImage>,
    encoded: BTreeMap<(u32, bool), Vec<u8>>,
    background: [u8; 3],
}

impl Icons {
    fn new(master: RgbaImage, background: [u8; 3]) -> Result<Self> {
        ensure!(
            master.dimensions() == (1024, 1024),
            "launcher source must be 1024 x 1024"
        );
        let mut levels = BTreeMap::from([(1024, master)]);
        for size in [512, 256, 128, 64, 32] {
            let previous = &levels[&(2 * size)];
            levels.insert(
                size,
                imageops::resize(previous, size, size, imageops::FilterType::Lanczos3),
            );
        }
        Ok(Self {
            levels,
            encoded: BTreeMap::new(),
            background,
        })
    }

    fn png(&mut self, size: u32, flatten: bool) -> Result<&[u8]> {
        let key = (size, flatten);
        if let std::collections::btree_map::Entry::Vacant(entry) = self.encoded.entry(key) {
            ensure!((1..=1024).contains(&size), "invalid icon dimension");
            let (_, source) = self
                .levels
                .range(size..)
                .next()
                .context("missing image level")?;
            let scaled;
            let rgba = if source.width() == size {
                source
            } else {
                scaled = imageops::resize(source, size, size, imageops::FilterType::Lanczos3);
                &scaled
            };
            let image = if flatten {
                DynamicImage::ImageRgb8(opaque(rgba, self.background))
            } else {
                DynamicImage::ImageRgba8(rgba.clone())
            };
            let mut bytes = Cursor::new(Vec::new());
            image.write_to(&mut bytes, ImageFormat::Png)?;
            entry.insert(bytes.into_inner());
        }
        Ok(&self.encoded[&key])
    }

    fn windows(&mut self) -> Result<()> {
        let out = Path::new("build/design/windows");
        fs::create_dir_all(out)?;
        for (file, edge) in [("Small", 44), ("Large", 150), ("StoreLogo", 50)] {
            fs::write(out.join(format!("{file}.png")), self.png(edge, false)?)?;
        }
        let sizes = [16u32, 24, 32, 48, 64, 128, 256];
        let mut ico = vec![0u8, 0, 1, 0, sizes.len() as u8, 0];
        let mut data = Vec::new();
        let base = 6 + 16 * sizes.len();
        for edge in sizes {
            let file = self.png(edge, false)?;
            // In ICO directory entries, dimension 256 is represented by a zero byte.
            ico.extend([edge as u8, edge as u8, 0, 0, 1, 0, 32, 0]);
            ico.extend(u32::try_from(file.len())?.to_le_bytes());
            ico.extend(u32::try_from(base + data.len())?.to_le_bytes());
            data.extend_from_slice(file);
        }
        ico.extend(data);
        fs::write(out.join("BiliMusic.ico"), ico)?;
        Ok(())
    }

    fn apple(&mut self, tokens: &Value) -> Result<()> {
        let path = "build/design/apple/Assets.xcassets";
        let info = json!({"author":"xcode","version":1});
        write_json(&format!("{path}/Contents.json"), &json!({"info":info}))?;
        let light = accent(color(tokens, "action")?);
        let mut dark = accent(color(tokens, "nightAction")?);
        dark["appearances"] = json!([{"appearance":"luminosity","value":"dark"}]);
        write_json(
            &format!("{path}/AccentColor.colorset/Contents.json"),
            &json!({"info":info,"colors":[light,dark]}),
        )?;
        let app = format!("{path}/AppIcon.appiconset");
        fs::create_dir_all(&app)?;
        let slots: BTreeMap<String, BTreeMap<String, Vec<u32>>> =
            serde_json::from_str(&fs::read_to_string("design/assets/AppleIconSizes.json")?)?;
        let mut images = Vec::new();
        for (idiom, sizes) in slots {
            ensure!(
                matches!(idiom.as_str(), "mac" | "iphone" | "ipad" | "ios-marketing"),
                "unsupported icon idiom"
            );
            for (points, scales) in sizes {
                let n = points.parse::<f64>()?;
                for scale in scales {
                    let edge = n * f64::from(scale);
                    ensure!(
                        edge.fract() == 0. && (1..=3).contains(&scale),
                        "invalid icon scale"
                    );
                    let name = format!("{idiom}_{points}@{scale}x.png");
                    fs::write(
                        format!("{app}/{name}"),
                        self.png(edge as u32, idiom != "mac")?,
                    )?;
                    images.push(json!({"idiom":idiom,"filename":name,"size":format!("{points}x{points}"),"scale":format!("{scale}x")}));
                }
            }
        }
        write_json(
            &format!("{app}/Contents.json"),
            &json!({"info":info,"images":images}),
        )
    }
}

pub fn generate(tokens: &Value) -> Result<()> {
    let master = image::open("design/icons/BiliMusic.png")?.into_rgba8();
    let mut icons = Icons::new(master, color(tokens, "primary")?)?;
    for (density, pixels) in [
        ("mdpi", 48),
        ("hdpi", 72),
        ("xhdpi", 96),
        ("xxhdpi", 144),
        ("xxxhdpi", 192),
    ] {
        let dir = format!("build/android/res/mipmap-{density}");
        fs::create_dir_all(&dir)?;
        fs::write(format!("{dir}/ic_launcher.png"), icons.png(pixels, false)?)?;
    }
    icons.apple(tokens)?;
    icons.windows()
}

#[cfg(test)]
mod tests {
    use super::*;
    use image::Rgba;
    #[test]
    fn ios_removes_alpha_and_preserves_the_source_colors() {
        let pixels = RgbaImage::from_fn(3, 1, |x, _| Rgba([40, 50, 60, [0, 128, 255][x as usize]]));
        let result = opaque(&pixels, [10, 20, 30]);
        assert_eq!(result.into_raw(), [10, 20, 30, 25, 35, 45, 40, 50, 60]);
    }
}
