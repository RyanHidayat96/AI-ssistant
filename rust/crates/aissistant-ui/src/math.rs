//! Pure-Rust LaTeX math AST parser & Unicode inline math formatter.

use serde::Serialize;

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
#[serde(tag = "kind", rename_all = "snake_case")]
pub enum MathNode {
    Row {
        items: Vec<MathNode>,
    },
    Text {
        value: String,
        italic: bool,
    },
    Frac {
        num: Box<MathNode>,
        den: Box<MathNode>,
    },
    Script {
        base: Box<MathNode>,
        #[serde(skip_serializing_if = "Option::is_none")]
        sup: Option<Box<MathNode>>,
        #[serde(skip_serializing_if = "Option::is_none")]
        sub: Option<Box<MathNode>>,
    },
    Sqrt {
        inner: Box<MathNode>,
    },
}

fn known_upright_func(name: &str) -> bool {
    matches!(
        name,
        "sin"
            | "cos"
            | "tan"
            | "csc"
            | "sec"
            | "cot"
            | "arcsin"
            | "arccos"
            | "arctan"
            | "sinh"
            | "cosh"
            | "tanh"
            | "log"
            | "ln"
            | "lg"
            | "exp"
            | "lim"
            | "max"
            | "min"
            | "sup"
            | "inf"
            | "det"
            | "dim"
            | "ker"
            | "gcd"
            | "mod"
            | "deg"
            | "arg"
            | "Pr"
    )
}

fn command_symbol(cmd: &str) -> Option<&'static str> {
    match cmd {
        "alpha" => Some("α"),
        "beta" => Some("β"),
        "gamma" => Some("γ"),
        "delta" => Some("δ"),
        "epsilon" | "varepsilon" => Some("ε"),
        "zeta" => Some("ζ"),
        "eta" => Some("η"),
        "theta" | "vartheta" => Some("θ"),
        "iota" => Some("ι"),
        "kappa" => Some("κ"),
        "lambda" => Some("λ"),
        "mu" => Some("μ"),
        "nu" => Some("ν"),
        "xi" => Some("ξ"),
        "pi" | "varpi" => Some("π"),
        "rho" | "varrho" => Some("ρ"),
        "sigma" | "varsigma" => Some("σ"),
        "tau" => Some("τ"),
        "upsilon" => Some("υ"),
        "phi" | "varphi" => Some("φ"),
        "chi" => Some("χ"),
        "psi" => Some("ψ"),
        "omega" => Some("ω"),
        "Gamma" => Some("Γ"),
        "Delta" => Some("Δ"),
        "Theta" => Some("Θ"),
        "Lambda" => Some("Λ"),
        "Xi" => Some("Ξ"),
        "Pi" => Some("Π"),
        "Sigma" => Some("Σ"),
        "Phi" => Some("Φ"),
        "Psi" => Some("Ψ"),
        "Omega" => Some("Ω"),
        "cdot" | "centerdot" => Some("·"),
        "times" => Some("×"),
        "div" => Some("÷"),
        "pm" => Some("±"),
        "mp" => Some("∓"),
        "le" | "leq" => Some("≤"),
        "ge" | "geq" => Some("≥"),
        "ne" | "neq" => Some("≠"),
        "approx" => Some("≈"),
        "equiv" => Some("≡"),
        "sim" => Some("∼"),
        "simeq" | "cong" => Some("≅"),
        "propto" => Some("∝"),
        "infty" => Some("∞"),
        "sum" => Some("∑"),
        "prod" => Some("∏"),
        "int" => Some("∫"),
        "iint" => Some("∬"),
        "oint" => Some("∮"),
        "partial" => Some("∂"),
        "nabla" => Some("∇"),
        "to" | "rightarrow" => Some("→"),
        "leftarrow" => Some("←"),
        "leftrightarrow" => Some("↔"),
        "Rightarrow" | "implies" => Some("⇒"),
        "Leftarrow" => Some("⇐"),
        "Leftrightarrow" | "iff" => Some("⇔"),
        "mapsto" => Some("↦"),
        "in" => Some("∈"),
        "notin" => Some("∉"),
        "ni" => Some("∋"),
        "subset" => Some("⊂"),
        "subseteq" => Some("⊆"),
        "supset" => Some("⊃"),
        "supseteq" => Some("⊇"),
        "cup" => Some("∪"),
        "cap" => Some("∩"),
        "emptyset" | "varnothing" => Some("∅"),
        "forall" => Some("∀"),
        "exists" => Some("∃"),
        "neg" | "lnot" => Some("¬"),
        "land" | "wedge" => Some("∧"),
        "lor" | "vee" => Some("∨"),
        "circ" => Some("°"),
        "deg" => Some("°"),
        "angle" => Some("∠"),
        "perp" => Some("⊥"),
        "parallel" => Some("∥"),
        "dots" | "ldots" => Some("…"),
        "cdots" => Some("⋯"),
        "prime" => Some("′"),
        "hbar" => Some("ℏ"),
        "ell" => Some("ℓ"),
        "Re" => Some("ℜ"),
        "Im" => Some("ℑ"),
        "langle" => Some("⟨"),
        "rangle" => Some("⟩"),
        "{" => Some("{"),
        "}" => Some("}"),
        "|" => Some("‖"),
        _ => None,
    }
}

struct Parser<'a> {
    chars: &'a [char],
    pos: usize,
}

impl<'a> Parser<'a> {
    fn new(chars: &'a [char]) -> Self {
        Self { chars, pos: 0 }
    }

    fn peek(&self) -> Option<char> {
        self.chars.get(self.pos).copied()
    }

    fn skip_ws(&mut self) {
        while let Some(c) = self.peek() {
            if c.is_whitespace() {
                self.pos += 1;
            } else {
                break;
            }
        }
    }

    fn read_command_name(&mut self) -> String {
        let Some(first) = self.peek() else {
            return String::new();
        };
        if !first.is_ascii_alphabetic() {
            self.pos += 1;
            return first.to_string();
        }
        let start = self.pos;
        while let Some(c) = self.peek() {
            if c.is_ascii_alphabetic() {
                self.pos += 1;
            } else {
                break;
            }
        }
        self.chars[start..self.pos].iter().collect()
    }

    fn read_braced_text(&mut self) -> String {
        self.skip_ws();
        if self.peek() != Some('{') {
            return self
                .peek()
                .map(|c| {
                    self.pos += 1;
                    c.to_string()
                })
                .unwrap_or_default();
        }
        self.pos += 1; // skip '{'
        let mut depth = 1usize;
        let start = self.pos;
        while self.pos < self.chars.len() {
            match self.chars[self.pos] {
                '{' => depth += 1,
                '}' => {
                    depth -= 1;
                    if depth == 0 {
                        let out: String = self.chars[start..self.pos].iter().collect();
                        self.pos += 1;
                        return out;
                    }
                }
                _ => {}
            }
            self.pos += 1;
        }
        self.chars[start..].iter().collect()
    }

    fn parse_row(&mut self, stop_at_brace: bool) -> MathNode {
        let mut items: Vec<MathNode> = Vec::new();
        while let Some(c) = self.peek() {
            if stop_at_brace && c == '}' {
                self.pos += 1;
                break;
            }
            if c.is_whitespace() {
                self.pos += 1;
                continue;
            }
            let atom = self.parse_atom();
            let mut sup: Option<Box<MathNode>> = None;
            let mut sub: Option<Box<MathNode>> = None;
            loop {
                self.skip_ws();
                match self.peek() {
                    Some('^') if sup.is_none() => {
                        self.pos += 1;
                        sup = Some(Box::new(self.parse_script_arg()));
                    }
                    Some('_') if sub.is_none() => {
                        self.pos += 1;
                        sub = Some(Box::new(self.parse_script_arg()));
                    }
                    _ => break,
                }
            }
            if sup.is_some() || sub.is_some() {
                items.push(MathNode::Script {
                    base: Box::new(atom),
                    sup,
                    sub,
                });
            } else {
                items.push(atom);
            }
        }
        compact_row(items)
    }

    fn parse_script_arg(&mut self) -> MathNode {
        self.skip_ws();
        if self.peek() == Some('{') {
            self.pos += 1;
            return self.parse_row(true);
        }
        self.parse_atom()
    }

    fn parse_atom(&mut self) -> MathNode {
        self.skip_ws();
        let Some(c) = self.peek() else {
            return MathNode::Text {
                value: String::new(),
                italic: false,
            };
        };

        if c == '{' {
            self.pos += 1;
            return self.parse_row(true);
        }

        if c == '\\' {
            self.pos += 1;
            let cmd = self.read_command_name();
            match cmd.as_str() {
                "frac" | "dfrac" | "tfrac" => {
                    let num = self.parse_script_arg();
                    let den = self.parse_script_arg();
                    return MathNode::Frac {
                        num: Box::new(num),
                        den: Box::new(den),
                    };
                }
                "sqrt" => {
                    // Skip optional [n] root index if present, then parse inner
                    self.skip_ws();
                    if self.peek() == Some('[') {
                        while let Some(ch) = self.peek() {
                            self.pos += 1;
                            if ch == ']' {
                                break;
                            }
                        }
                    }
                    let inner = self.parse_script_arg();
                    return MathNode::Sqrt {
                        inner: Box::new(inner),
                    };
                }
                "text" | "mathrm" | "operatorname" | "mathbf" | "boldsymbol" | "mathcal"
                | "mathbb" => {
                    let inner = self.read_braced_text();
                    return MathNode::Text {
                        value: inner,
                        italic: false,
                    };
                }
                "left" | "right" | "big" | "Big" | "bigg" | "Bigg" => {
                    self.skip_ws();
                    return match self.peek() {
                        Some('.') => {
                            self.pos += 1;
                            MathNode::Text {
                                value: String::new(),
                                italic: false,
                            }
                        }
                        Some('\\') => self.parse_atom(),
                        Some(d) => {
                            self.pos += 1;
                            MathNode::Text {
                                value: d.to_string(),
                                italic: false,
                            }
                        }
                        None => MathNode::Text {
                            value: String::new(),
                            italic: false,
                        },
                    };
                }
                "," | ";" | ":" | "!" | "quad" | "qquad" | " " => {
                    let sp = if cmd == "!" {
                        ""
                    } else if cmd == "quad" || cmd == "qquad" {
                        "  "
                    } else {
                        " "
                    };
                    return MathNode::Text {
                        value: sp.to_string(),
                        italic: false,
                    };
                }
                _ => {
                    if let Some(sym) = command_symbol(&cmd) {
                        let padded = match cmd.as_str() {
                            "cdot" | "times" | "div" | "pm" | "mp" | "le" | "leq" | "ge"
                            | "geq" | "ne" | "neq" | "approx" | "equiv" | "sim" | "simeq"
                            | "cong" | "propto" | "to" | "rightarrow" | "leftarrow"
                            | "leftrightarrow" | "Rightarrow" | "implies" | "Leftarrow"
                            | "Leftrightarrow" | "iff" | "mapsto" | "in" | "notin" | "ni"
                            | "subset" | "subseteq" | "supset" | "supseteq" | "cup" | "cap"
                            | "land" | "wedge" | "lor" | "vee" => format!(" {sym} "),
                            _ => sym.to_string(),
                        };
                        return MathNode::Text {
                            value: padded,
                            italic: false,
                        };
                    }
                    if known_upright_func(&cmd) {
                        return MathNode::Text {
                            value: cmd,
                            italic: false,
                        };
                    }
                    return MathNode::Text {
                        value: cmd,
                        italic: false,
                    };
                }
            }
        }

        if c.is_ascii_digit() || c == '.' {
            let start = self.pos;
            while let Some(ch) = self.peek() {
                if ch.is_ascii_digit() || ch == '.' {
                    self.pos += 1;
                } else {
                    break;
                }
            }
            return MathNode::Text {
                value: self.chars[start..self.pos].iter().collect(),
                italic: false,
            };
        }

        if c.is_ascii_alphabetic() {
            // Check if followed by letters forming an upright function name like sin/cos/log
            let start = self.pos;
            while let Some(ch) = self.peek() {
                if ch.is_ascii_alphabetic() {
                    self.pos += 1;
                } else {
                    break;
                }
            }
            let word: String = self.chars[start..self.pos].iter().collect();
            if known_upright_func(&word) {
                return MathNode::Text {
                    value: word,
                    italic: false,
                };
            }
            // Only consume 1 letter so each variable gets its own base/script cleanly (e.g. m_1)
            self.pos = start + 1;
            return MathNode::Text {
                value: c.to_string(),
                italic: true,
            };
        }

        self.pos += 1;
        let op = match c {
            '=' | '+' | '-' | '<' | '>' => format!(" {c} "),
            ',' => ", ".to_string(),
            _ => c.to_string(),
        };
        MathNode::Text {
            value: op,
            italic: false,
        }
    }
}

fn compact_row(items: Vec<MathNode>) -> MathNode {
    let mut cleaned: Vec<MathNode> = Vec::with_capacity(items.len());
    for item in items {
        if let MathNode::Text { value, .. } = &item
            && value.is_empty()
        {
            continue;
        }
        if let MathNode::Row { items: inner } = item {
            for sub in inner {
                cleaned.push(sub);
            }
            continue;
        }
        cleaned.push(item);
    }
    if cleaned.len() == 1 {
        cleaned.remove(0)
    } else {
        MathNode::Row { items: cleaned }
    }
}

pub fn parse_math_ast_json(tex: Option<String>) -> Result<String, String> {
    let raw = tex.unwrap_or_default();
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return serde_json::to_string(&MathNode::Row { items: Vec::new() })
            .map_err(|e| e.to_string());
    }
    let chars: Vec<char> = trimmed.chars().collect();
    let mut parser = Parser::new(&chars);
    let node = parser.parse_row(false);
    serde_json::to_string(&node).map_err(|e| e.to_string())
}

fn sup_char(c: char) -> Option<char> {
    match c {
        '0' => Some('⁰'),
        '1' => Some('¹'),
        '2' => Some('²'),
        '3' => Some('³'),
        '4' => Some('⁴'),
        '5' => Some('⁵'),
        '6' => Some('⁶'),
        '7' => Some('⁷'),
        '8' => Some('⁸'),
        '9' => Some('⁹'),
        '+' => Some('⁺'),
        '-' => Some('⁻'),
        '=' => Some('⁼'),
        '(' => Some('⁽'),
        ')' => Some('⁾'),
        'n' => Some('ⁿ'),
        'i' => Some('ⁱ'),
        _ => None,
    }
}

fn sub_char(c: char) -> Option<char> {
    match c {
        '0' => Some('₀'),
        '1' => Some('₁'),
        '2' => Some('₂'),
        '3' => Some('₃'),
        '4' => Some('₄'),
        '5' => Some('₅'),
        '6' => Some('₆'),
        '7' => Some('₇'),
        '8' => Some('₈'),
        '9' => Some('₉'),
        '+' => Some('₊'),
        '-' => Some('₋'),
        '=' => Some('₌'),
        '(' => Some('₍'),
        ')' => Some('₎'),
        'a' => Some('ₐ'),
        'e' => Some('ₑ'),
        'h' => Some('ₕ'),
        'i' => Some('ᵢ'),
        'j' => Some('ⱼ'),
        'k' => Some('ₖ'),
        'l' => Some('ₗ'),
        'm' => Some('ₘ'),
        'n' => Some('ₙ'),
        'o' => Some('ₒ'),
        'p' => Some('ₚ'),
        'r' => Some('ᵣ'),
        's' => Some('ₛ'),
        't' => Some('ₜ'),
        'u' => Some('ᵤ'),
        'v' => Some('ᵥ'),
        'x' => Some('ₓ'),
        _ => None,
    }
}

fn needs_parens(node: &MathNode) -> bool {
    matches!(node, MathNode::Row { .. } | MathNode::Frac { .. })
}

fn render_inline_node(node: &MathNode, out: &mut String) {
    match node {
        MathNode::Row { items } => {
            for item in items {
                render_inline_node(item, out);
            }
        }
        MathNode::Text { value, .. } => {
            out.push_str(value);
        }
        MathNode::Frac { num, den } => {
            if needs_parens(num) {
                out.push('(');
                render_inline_node(num, out);
                out.push(')');
            } else {
                render_inline_node(num, out);
            }
            out.push('/');
            if needs_parens(den) {
                out.push('(');
                render_inline_node(den, out);
                out.push(')');
            } else {
                render_inline_node(den, out);
            }
        }
        MathNode::Sqrt { inner } => {
            out.push('√');
            if needs_parens(inner) {
                out.push('(');
                render_inline_node(inner, out);
                out.push(')');
            } else {
                render_inline_node(inner, out);
            }
        }
        MathNode::Script { base, sup, sub } => {
            render_inline_node(base, out);
            if let Some(sub_node) = sub {
                let mut tmp = String::new();
                render_inline_node(sub_node, &mut tmp);
                let trimmed = tmp.trim();
                let mapped: Option<String> = trimmed.chars().map(sub_char).collect();
                match mapped {
                    Some(s) if !s.is_empty() => out.push_str(&s),
                    _ => {
                        out.push('_');
                        out.push_str(trimmed);
                    }
                }
            }
            if let Some(sup_node) = sup {
                let mut tmp = String::new();
                render_inline_node(sup_node, &mut tmp);
                let trimmed = tmp.trim();
                if trimmed == "°" {
                    out.push('°');
                } else {
                    let mapped: Option<String> = trimmed.chars().map(sup_char).collect();
                    match mapped {
                        Some(s) if !s.is_empty() => out.push_str(&s),
                        _ => {
                            out.push('^');
                            if trimmed.chars().count() > 1 {
                                out.push('(');
                                out.push_str(trimmed);
                                out.push(')');
                            } else {
                                out.push_str(trimmed);
                            }
                        }
                    }
                }
            }
        }
    }
}

pub fn format_inline_math(tex: Option<String>) -> Result<String, String> {
    let raw = tex.unwrap_or_default();
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return Ok(String::new());
    }
    let chars: Vec<char> = trimmed.chars().collect();
    let mut parser = Parser::new(&chars);
    let node = parser.parse_row(false);
    let mut out = String::new();
    render_inline_node(&node, &mut out);
    // Collapse accidental double spaces cleanly
    let mut normalized = String::with_capacity(out.len());
    let mut prev_space = false;
    for ch in out.chars() {
        if ch == ' ' {
            if !prev_space && !normalized.is_empty() {
                normalized.push(' ');
            }
            prev_space = true;
        } else {
            prev_space = false;
            normalized.push(ch);
        }
    }
    Ok(normalized.trim().to_string())
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::Value;

    #[test]
    fn parses_newton_gravity_ast_and_unicode() {
        let tex = r"F = G \frac{m_1 m_2}{r^2}";
        let json = parse_math_ast_json(Some(tex.to_string())).unwrap();
        let val: Value = serde_json::from_str(&json).unwrap();
        assert_eq!(val["kind"], "row");
        let items = val["items"].as_array().unwrap();
        assert!(items.iter().any(|n| n["kind"] == "frac"));

        let inline = format_inline_math(Some(tex.to_string())).unwrap();
        assert_eq!(inline, "F = G(m₁m₂)/r²");

        let compact = format_inline_math(Some("E = m c^2".to_string())).unwrap();
        assert_eq!(compact, "E = mc²");
    }

    #[test]
    fn parses_sqrt_greek_and_nested_braces_without_panics() {
        let inline = format_inline_math(Some(
            r"\alpha + \beta \le \sqrt{a^2 + b^2} \to \infty".to_string(),
        ))
        .unwrap();
        assert!(inline.contains("α + β ≤ √(a² + b²) → ∞"), "got: {inline}");

        // Malformed / unclosed braces never panic
        let broken = parse_math_ast_json(Some(r"\frac{a+b}{c".to_string())).unwrap();
        let v: Value = serde_json::from_str(&broken).unwrap();
        assert_eq!(v["kind"], "frac");
    }
}
