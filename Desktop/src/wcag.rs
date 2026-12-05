//! WCAG 2.2 AA regression checks.
//!
//! Colour tests parse the real stylesheet tokens and calculate contrast, so
//! the palette cannot drift away from the accessible values. Structural tests
//! parse the UI source to keep names, labels, live regions, focus, target
//! sizes and reflow guarantees from being lost in future changes.
//!
//! Coverage includes 1.3.1 (structure), 1.3.5 (input purpose), 1.4.3
//! (contrast), 1.4.10 (reflow at 320px), 2.1.1 (keyboard controls), 2.3.3
//! (reduced motion), 2.4.7 (focus visible), 2.5.8 (target size), 3.1.1 (page
//! language), 4.1.2 (name, role, value) and 4.1.3 (status messages).
//! These are automated guards, not a replacement for a screen-reader pass.

use std::collections::HashMap;

const CSS: &str = include_str!("../assets/style.css");
const APP: &str = include_str!("app.rs");
const MAIN: &str = include_str!("main.rs");

#[derive(Debug, Clone, Copy, PartialEq)]
struct Rgba {
    r: f32,
    g: f32,
    b: f32,
    a: f32,
}

fn parse_color(raw: &str) -> Rgba {
    let raw = raw.trim();
    if let Some(hex) = raw.strip_prefix('#') {
        let (r, g, b, a) = match hex.len() {
            3 => {
                let r = u8::from_str_radix(&hex[0..1].repeat(2), 16).unwrap();
                let g = u8::from_str_radix(&hex[1..2].repeat(2), 16).unwrap();
                let b = u8::from_str_radix(&hex[2..3].repeat(2), 16).unwrap();
                (r, g, b, 255)
            }
            6 => (
                u8::from_str_radix(&hex[0..2], 16).unwrap(),
                u8::from_str_radix(&hex[2..4], 16).unwrap(),
                u8::from_str_radix(&hex[4..6], 16).unwrap(),
                255,
            ),
            8 => (
                u8::from_str_radix(&hex[0..2], 16).unwrap(),
                u8::from_str_radix(&hex[2..4], 16).unwrap(),
                u8::from_str_radix(&hex[4..6], 16).unwrap(),
                u8::from_str_radix(&hex[6..8], 16).unwrap(),
            ),
            _ => panic!("unsupported hex colour: {raw}"),
        };
        return Rgba {
            r: r as f32,
            g: g as f32,
            b: b as f32,
            a: a as f32 / 255.0,
        };
    }

    if let Some(inner) = raw.strip_prefix("rgba(").and_then(|v| v.strip_suffix(')')) {
        let parts: Vec<f32> = inner
            .split(',')
            .map(|part| part.trim().parse::<f32>().unwrap())
            .collect();
        assert_eq!(parts.len(), 4, "expected rgba(r, g, b, a): {raw}");
        return Rgba {
            r: parts[0],
            g: parts[1],
            b: parts[2],
            a: parts[3],
        };
    }

    panic!("unsupported colour: {raw}");
}

fn block(selector: &str) -> HashMap<String, String> {
    let needle = format!("{selector} {{");
    let start = CSS
        .find(&needle)
        .unwrap_or_else(|| panic!("missing CSS selector {selector}"));
    let body_start = start + needle.len();
    let body_end = CSS[body_start..]
        .find('}')
        .map(|offset| body_start + offset)
        .expect("unterminated CSS block");
    let mut tokens = HashMap::new();
    for line in CSS[body_start..body_end].lines() {
        let line = line.trim();
        if let Some(rest) = line.strip_prefix("--") {
            if let Some((name, value)) = rest.split_once(':') {
                let value = value.trim().trim_end_matches(';').trim();
                tokens.insert(format!("--{name}"), value.to_string());
            }
        }
    }
    tokens
}

fn token<'a>(tokens: &'a HashMap<String, String>, name: &str) -> &'a str {
    tokens
        .get(name)
        .unwrap_or_else(|| panic!("missing token {name}"))
}

fn over(fg: Rgba, bg: Rgba) -> Rgba {
    Rgba {
        r: fg.r * fg.a + bg.r * (1.0 - fg.a),
        g: fg.g * fg.a + bg.g * (1.0 - fg.a),
        b: fg.b * fg.a + bg.b * (1.0 - fg.a),
        a: 1.0,
    }
}

fn luminance(color: Rgba) -> f32 {
    fn channel(value: f32) -> f32 {
        let value = value / 255.0;
        if value <= 0.03928 {
            value / 12.92
        } else {
            ((value + 0.055) / 1.055).powf(2.4)
        }
    }
    0.2126 * channel(color.r) + 0.7152 * channel(color.g) + 0.0722 * channel(color.b)
}

fn contrast(a: Rgba, b: Rgba) -> f32 {
    let (lighter, darker) = {
        let la = luminance(a);
        let lb = luminance(b);
        if la >= lb {
            (la, lb)
        } else {
            (lb, la)
        }
    };
    (lighter + 0.05) / (darker + 0.05)
}

fn assert_text_contrast(name: &str, fg: &str, fg_value: &str, bg: &str, bg_value: &str) {
    let ratio = contrast(parse_color(fg_value), parse_color(bg_value));
    assert!(
        ratio >= 4.5,
        "{name}: {fg}={fg_value} on {bg}={bg_value} has contrast {ratio:.2}:1, needs 4.5:1"
    );
}

fn assert_ui_contrast(name: &str, fg: Rgba, bg: Rgba) {
    let ratio = contrast(fg, bg);
    assert!(
        ratio >= 3.0,
        "{name}: contrast {ratio:.2}:1, needs 3:1 for non-text UI"
    );
}

/// Text drawn over a translucent layer (banners, selected rows) must be
/// measured against the composited colour, not the translucent colour alone.
fn assert_text_on_layer(
    name: &str,
    fg_value: &str,
    layer_value: &str,
    base_value: &str,
) {
    let layer = over(parse_color(layer_value), parse_color(base_value));
    let ratio = contrast(parse_color(fg_value), layer);
    assert!(
        ratio >= 4.5,
        "{name}: text {fg_value} on {layer_value} over {base_value} has contrast {ratio:.2}:1, needs 4.5:1"
    );
}

fn assert_ui_on_layer(name: &str, fg_value: &str, layer_value: &str, base_value: &str) {
    let layer = over(parse_color(layer_value), parse_color(base_value));
    assert_ui_contrast(name, parse_color(fg_value), layer);
}

#[test]
fn light_theme_text_passes_wcag_aa() {
    let t = block(":root");
    for bg in ["--color-background-body", "--color-background-surface"] {
        assert_text_contrast(
            "primary text",
            "--color-text-primary",
            token(&t, "--color-text-primary"),
            bg,
            token(&t, bg),
        );
        assert_text_contrast(
            "secondary text",
            "--color-text-secondary",
            token(&t, "--color-text-secondary"),
            bg,
            token(&t, bg),
        );
    }
    assert_text_contrast(
        "primary button label",
        "--color-on-accent",
        token(&t, "--color-on-accent"),
        "--color-accent",
        token(&t, "--color-accent"),
    );
    assert_text_contrast(
        "error banner text",
        "--color-text-error",
        token(&t, "--color-text-error"),
        "--color-background-surface",
        token(&t, "--color-background-surface"),
    );
    assert_text_on_layer(
        "error banner text on error background",
        token(&t, "--color-text-error"),
        token(&t, "--color-error-muted"),
        token(&t, "--color-background-surface"),
    );
    assert_text_on_layer(
        "primary text on selected/hover fill",
        token(&t, "--color-text-primary"),
        token(&t, "--color-neutral"),
        token(&t, "--color-background-body"),
    );
    assert_text_on_layer(
        "secondary text on selected/hover fill",
        token(&t, "--color-text-secondary"),
        token(&t, "--color-neutral"),
        token(&t, "--color-background-body"),
    );
    assert_ui_contrast(
        "focus ring on page",
        parse_color(token(&t, "--color-accent")),
        parse_color(token(&t, "--color-background-body")),
    );
    assert_ui_contrast(
        "focus ring on card",
        parse_color(token(&t, "--color-accent")),
        parse_color(token(&t, "--color-background-surface")),
    );
    assert_ui_contrast(
        "progress fill against track",
        parse_color(token(&t, "--color-accent")),
        parse_color(token(&t, "--color-track")),
    );
}

#[test]
fn dark_theme_text_passes_wcag_aa() {
    let t = block(".app.dark");
    for bg in ["--color-background-body", "--color-background-surface"] {
        assert_text_contrast(
            "primary text",
            "--color-text-primary",
            token(&t, "--color-text-primary"),
            bg,
            token(&t, bg),
        );
        assert_text_contrast(
            "secondary text",
            "--color-text-secondary",
            token(&t, "--color-text-secondary"),
            bg,
            token(&t, bg),
        );
    }
    assert_text_contrast(
        "primary button label",
        "--color-on-accent",
        token(&t, "--color-on-accent"),
        "--color-accent",
        token(&t, "--color-accent"),
    );
    assert_text_contrast(
        "error banner text",
        "--color-text-error",
        token(&t, "--color-text-error"),
        "--color-background-surface",
        token(&t, "--color-background-surface"),
    );
    assert_text_on_layer(
        "error banner text on error background",
        token(&t, "--color-text-error"),
        token(&t, "--color-error-muted"),
        token(&t, "--color-background-surface"),
    );
    assert_text_on_layer(
        "primary text on selected/hover fill",
        token(&t, "--color-text-primary"),
        token(&t, "--color-neutral"),
        token(&t, "--color-background-body"),
    );
    assert_text_on_layer(
        "secondary text on selected/hover fill",
        token(&t, "--color-text-secondary"),
        token(&t, "--color-neutral"),
        token(&t, "--color-background-body"),
    );
    assert_ui_contrast(
        "focus ring on page",
        parse_color(token(&t, "--color-accent")),
        parse_color(token(&t, "--color-background-body")),
    );
    assert_ui_contrast(
        "focus ring on card",
        parse_color(token(&t, "--color-accent")),
        parse_color(token(&t, "--color-background-surface")),
    );
    assert_ui_contrast(
        "progress fill against track",
        parse_color(token(&t, "--color-accent")),
        parse_color(token(&t, "--color-track")),
    );
}

fn check_reader_theme(selector: &str) {
    let t = block(selector);
    let bg = parse_color(token(&t, "--reader-bg"));
    let surface = parse_color(token(&t, "--reader-surface"));
    let text = parse_color(token(&t, "--reader-text"));
    let muted = parse_color(token(&t, "--reader-muted"));
    let accent = parse_color(token(&t, "--reader-accent"));
    let current = over(parse_color(token(&t, "--reader-current")), bg);

    for (label, fg) in [("body text", text), ("secondary text", muted)] {
        for (where_label, where_bg) in [("page", bg), ("contents panel", surface)] {
            let ratio = contrast(fg, where_bg);
            assert!(
                ratio >= 4.5,
                "{selector} {label} on {where_label} has contrast {ratio:.2}:1"
            );
        }
    }

    for (label, fg) in [
        ("selected contents row", text),
        ("contents numbers", muted),
    ] {
        let ratio = contrast(fg, current);
        assert!(
            ratio >= 4.5,
            "{selector} {label} on selected row has contrast {ratio:.2}:1"
        );
    }

    assert_text_contrast(
        &format!("{selector} selected settings control"),
        "--reader-on-accent",
        token(&t, "--reader-on-accent"),
        "--reader-accent",
        token(&t, "--reader-accent"),
    );
    assert_ui_contrast(
        &format!("{selector} progress fill"),
        accent,
        parse_color(token(&t, "--reader-border")),
    );
    assert_ui_contrast(&format!("{selector} focus ring"), accent, bg);
}

#[test]
fn every_reader_theme_passes_wcag_aa() {
    check_reader_theme(".reader.light");
    check_reader_theme(".reader.sepia");
    check_reader_theme(".reader.dark");
}

#[test]
fn media_overlays_pass_contrast() {
    let t = block(":root");
    assert_text_on_layer(
        "format badge on the lightest possible cover",
        token(&t, "--color-on-media"),
        token(&t, "--color-media-scrim"),
        "#ffffff",
    );
    assert_ui_on_layer(
        "favorite control on the lightest possible cover",
        token(&t, "--color-on-media"),
        token(&t, "--color-media-control"),
        "#ffffff",
    );
}

/// Extract the body of each `marker` block from the Rust source. Braces inside
/// string literals are ignored so `class: "{dynamic}"` does not end a block.
fn source_blocks<'a>(source: &'a str, marker: &str) -> Vec<&'a str> {
    let bytes = source.as_bytes();
    let mut blocks = Vec::new();
    let mut search_from = 0;

    while let Some(offset) = source[search_from..].find(marker) {
        let open = search_from + offset + marker.len() - 1;
        let mut depth = 0usize;
        let mut i = open;
        let mut in_string = false;
        let mut escaped = false;

        while i < bytes.len() {
            let ch = bytes[i] as char;
            if in_string {
                if escaped {
                    escaped = false;
                } else if ch == '\\' {
                    escaped = true;
                } else if ch == '"' {
                    in_string = false;
                }
            } else {
                match ch {
                    '"' => in_string = true,
                    '{' => depth += 1,
                    '}' => {
                        depth = depth.saturating_sub(1);
                        if depth == 0 {
                            i += 1;
                            break;
                        }
                    }
                    _ => {}
                }
            }
            i += 1;
        }

        if depth == 0 {
            blocks.push(&source[open + 1..i - 1]);
        }
        search_from = i.max(open + 1);
    }

    blocks
}

#[test]
fn every_input_has_a_programmatic_name() {
    let inputs = source_blocks(APP, "input {");
    assert!(inputs.len() >= 6, "expected the app's form inputs, found {}", inputs.len());
    for (index, input) in inputs.iter().enumerate() {
        assert!(
            input.contains("aria_label:") || input.contains("id:"),
            "input {} is missing an accessible name:\n{}",
            index + 1,
            input
        );
    }

    let autocomplete = APP.matches("autocomplete:").count();
    assert!(
        autocomplete >= 5,
        "email/password/domain fields need autocomplete hints, found {autocomplete}"
    );
}

#[test]
fn icon_buttons_have_accessible_names() {
    let mut icon_buttons = 0;
    for button in source_blocks(APP, "button {") {
        if !button.contains("icon(") {
            continue;
        }
        icon_buttons += 1;
        assert!(
            button.contains("aria_label:") || button.contains("span {"),
            "icon-only button has no accessible name:\n{button}"
        );
    }
    assert!(icon_buttons > 0, "expected icon buttons in the UI");
}

#[test]
fn dynamic_status_messages_are_announced() {
    assert!(
        APP.matches("role: \"status\"").count() >= 2,
        "login and search status messages must use role=status"
    );
    assert!(
        APP.matches("aria_live: \"polite\"").count() >= 2,
        "live status messages must be polite"
    );
}

#[test]
fn selection_states_are_programmatic() {
    assert!(
        APP.matches("aria_pressed:").count() >= 5,
        "toggle/segment controls must expose aria-pressed"
    );
    assert!(
        APP.matches("aria_current:").count() >= 2,
        "navigation and contents need aria-current"
    );
}

#[test]
fn page_metadata_is_set() {
    assert!(APP.contains("document.title = 'Estante'"));
    assert!(APP.contains("document.documentElement.lang = 'en'"));
}

#[test]
fn focus_and_reduced_motion_are_preserved() {
    assert!(CSS.contains(":focus-visible"));
    assert!(CSS.contains("outline: 2px solid var(--accent)"));
    assert!(
        CSS.contains("box-shadow: inset 0 0 0 1px var(--accent)"),
        "inputs need a visible focus ring to replace the removed outline"
    );
    assert!(CSS.contains("@media (prefers-reduced-motion: reduce)"));
    assert!(CSS.contains("transition-duration: 0.001ms"));
}

#[test]
fn targets_and_small_text_meet_minimums() {
    let t = block(":root");
    for name in [
        "--size-element-sm",
        "--size-element-md",
        "--size-element-lg",
    ] {
        let value = token(&t, name);
        let px: f32 = value
            .trim_end_matches("px")
            .parse()
            .unwrap_or_else(|_| panic!("{name} is not a pixel value: {value}"));
        assert!(px >= 24.0, "{name}={value} is below the 24px target minimum");
    }

    let rem = |name: &str| -> f32 {
        let value = token(&t, name)
            .split_whitespace()
            .next()
            .unwrap()
            .trim_end_matches(';');
        value
            .trim_end_matches("rem")
            .parse::<f32>()
            .unwrap_or_else(|_| panic!("{name} is not a rem value: {value}"))
            * 16.0
    };
    assert!(rem("--font-size-sm") >= 12.0, "supporting text must be >=12px");
    assert!(rem("--font-size-base") >= 14.0, "body text must be >=14px");
    assert!(
        !CSS.contains("font-size: 11px"),
        "avoid sub-12px text for labels and metadata"
    );
}

#[test]
fn cover_images_have_alt_text() {
    let images = source_blocks(APP, "img {");
    assert!(images.len() >= 2, "expected library and continue-reading covers");
    for image in images {
        assert!(
            image.contains("alt:"),
            "cover image is missing alt text:\n{image}"
        );
    }
}

#[test]
fn brand_logo_is_a_bookshelf_svg() {
    let logo = source_blocks(APP, "div {")
        .into_iter()
        .filter(|block| block.contains("class: \"logo\""))
        .min_by_key(|block| block.len())
        .expect("the brand logo element is missing");

    assert!(
        !logo.contains("\"E\""),
        "the logo must be a real mark, not a placeholder letter:\n{logo}"
    );
    assert!(
        logo.contains("svg {") && logo.contains("view_box: \"0 0 24 24\""),
        "the logo must render an SVG mark with a viewBox:\n{logo}"
    );
    for shelf in ["M3.5 4h17", "M3.5 12h17", "M3.5 20h17"] {
        assert!(
            logo.contains(shelf),
            "the bookshelf logo is missing its shelf board {shelf}:\n{logo}"
        );
    }
}

#[test]
fn landmarks_and_headings_are_present() {
    for needle in [
        "nav { class: \"nav\", aria_label: \"Primary\"",
        "main { class: \"content\"",
        "aria_label: \"Table of contents\"",
        "aria_label: \"Book reader\"",
        "h1 { class: \"page-title\"",
        "h3 { class: \"book-title\"",
    ] {
        assert!(APP.contains(needle), "missing accessibility landmark: {needle}");
    }
}

#[test]
fn reader_exposes_keyboard_shortcuts() {
    assert!(APP.contains("Key::ArrowRight"));
    assert!(APP.contains("Key::ArrowLeft"));
    assert!(APP.contains("Key::Escape"));
    assert!(
        APP.contains("tabindex: \"0\"") && APP.contains("onkeydown:"),
        "the reader surface must be focusable and handle key events"
    );
}

#[test]
fn reading_settings_and_chapter_scrubber_are_accessible() {
    for needle in [
        "role: \"dialog\"",
        "aria_modal: \"true\"",
        "aria_label: \"Reading settings\"",
        "aria_label: \"Close reading settings\"",
        "aria_label: \"Line spacing\"",
        "aria_label: \"Typeface\"",
        "aria_label: \"Page width\"",
        "aria_label: \"Text alignment\"",
        "aria_label: \"Page theme\"",
        "aria_label: \"Start maximized\"",
    ] {
        assert!(APP.contains(needle), "missing reader settings label: {needle}");
    }

    let scrubber = source_blocks(APP, "input {")
        .into_iter()
        .find(|input| input.contains("reader-scrubber"))
        .expect("chapter scrubber input is missing");
    for needle in [
        "r#type: \"range\"",
        "aria_label: \"Chapter\"",
        "aria_valuetext:",
        "onchange:",
    ] {
        assert!(
            scrubber.contains(needle),
            "chapter scrubber is missing {needle}:\n{scrubber}"
        );
    }

    assert!(
        APP.contains("--reader-line-height: {line_height}"),
        "the saved line spacing must reach the reading surface"
    );
    assert!(CSS.contains("line-height: var(--reader-line-height, 1.7)"));
}

#[test]
fn window_can_reflow_to_320px() {
    assert!(
        MAIN.contains("LogicalSize::new(320.0, 480.0)"),
        "the window minimum must allow the 320px WCAG reflow width"
    );
}
