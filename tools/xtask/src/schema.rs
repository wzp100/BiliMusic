use anyhow::{anyhow, bail, ensure, Result};
use heck::ToUpperCamelCase;
use quote::ToTokens;
use serde::Serialize;
use std::{collections::BTreeMap, fs};
use syn::{Fields, GenericArgument, Item, PathArguments, Type};

#[derive(Serialize, Debug, Clone)]
pub struct Feature {
    pub id: String,
    pub scope: String,
    pub source: String,
    pub triggers: Vec<String>,
}
pub type Features = BTreeMap<String, Feature>;
pub type Interface = BTreeMap<String, String>;

fn ty(t: &Type) -> Result<String> {
    let Type::Path(path) = t else {
        bail!("unsupported binding type: {}", t.to_token_stream())
    };
    let p = path.path.segments.last().unwrap();
    let name = p.ident.to_string();
    if let PathArguments::AngleBracketed(args) = &p.arguments {
        let Some(GenericArgument::Type(inner)) = args.args.first() else {
            bail!("missing argument")
        };
        return Ok(format!(
            "{}{}",
            ty(inner)?,
            match name.as_str() {
                "Vec" => "[]",
                "Option" => "?",
                _ => bail!("unsupported wrapper {name}"),
            }
        ));
    }
    Ok(match name.as_str() {
        "String" => "string",
        "i64" => "long",
        "i32" => "int",
        "u64" => "ulong",
        "u32" => "uint",
        "f64" => "double",
        _ => &name,
    }
    .to_string())
}
fn fields(f: &Fields) -> Result<String> {
    f.iter()
        .map(|field| {
            Ok(format!(
                "{} {}",
                ty(&field.ty)?,
                field
                    .ident
                    .as_ref()
                    .ok_or_else(|| anyhow!("expected named fields"))?
                    .to_string()
                    .to_upper_camel_case()
            ))
        })
        .collect::<Result<Vec<_>>>()
        .map(|v| v.join(", "))
}
fn annotated(attrs: &[syn::Attribute], owner: &str, features: &mut Features) -> Result<()> {
    for attr in attrs {
        if !attr.path().is_ident("doc") {
            continue;
        }
        let syn::Meta::NameValue(v) = &attr.meta else {
            continue;
        };
        let syn::Expr::Lit(syn::ExprLit {
            lit: syn::Lit::Str(lit),
            ..
        }) = &v.value
        else {
            continue;
        };
        let value = lit.value();
        let Some(contract) = value.trim().strip_prefix("@feature ") else {
            continue;
        };
        let mut cols = contract.split_whitespace();
        let id = cols
            .next()
            .ok_or_else(|| anyhow!("missing feature id"))?
            .to_owned();
        let scope = cols.next().unwrap_or("all").to_owned();
        let triggers = match cols.next() {
            Some(s) => s
                .strip_prefix("via=")
                .ok_or_else(|| anyhow!("invalid feature trigger {s}"))?
                .split(',')
                .map(str::to_owned)
                .collect(),
            None => vec![id.clone()],
        };
        ensure!(
            cols.next().is_none()
                && id.contains('.')
                && id.split('.').all(|part| !part.is_empty()
                    && part.bytes().all(|b| b.is_ascii_lowercase() || b == b'_')),
            "invalid feature {contract}"
        );
        ensure!(
            features
                .insert(
                    id.clone(),
                    Feature {
                        id: id.clone(),
                        scope,
                        triggers,
                        source: owner.into()
                    }
                )
                .is_none(),
            "duplicate feature {id}"
        );
    }
    Ok(())
}

// The generated record signatures capture field types and order. Preserve
// Serde's wire names and UniFFI discriminants too, even for fieldless enums.
fn wire(attrs: &[syn::Attribute], fields: &Fields) -> String {
    fn serde_attrs(attrs: &[syn::Attribute]) -> String {
        attrs
            .iter()
            .filter(|a| a.path().is_ident("serde"))
            .map(|a| a.to_token_stream().to_string())
            .collect::<Vec<_>>()
            .join(" ")
    }
    std::iter::once(serde_attrs(attrs))
        .chain(fields.iter().map(|f| {
            format!(
                "{} {}",
                f.ident
                    .as_ref()
                    .map(ToString::to_string)
                    .unwrap_or_default(),
                serde_attrs(&f.attrs)
            )
        }))
        .collect::<Vec<_>>()
        .join("|")
}

fn require_feature(owner: &str, declared: bool) -> Result<()> {
    // Subscription, OS lifecycle, feedback, cancellation, and the two
    // continuations of already-declared user actions have no second UI.
    if owner.starts_with("Feed.") || owner.starts_with("Command.") {
        ensure!(
            declared
                || matches!(
                    owner,
                    "Command.Snapshot"
                        | "Command.Cancel"
                        | "Command.Feedback"
                        | "Command.CompleteVerification"
                        | "Command.LoginSms"
                        | "Command.CatalogVisibility"
                        | "Command.Background"
                        | "Command.Foreground"
                        | "Command.VaultFailed"
                ),
            "{owner} must declare a stable @feature ID"
        );
    }
    Ok(())
}

pub struct Schema {
    pub features: Features,
    pub interface: Interface,
    pub csharp: String,
}

pub fn read() -> Result<Schema> {
    let mut features = Features::new();
    let mut interface = Interface::new();
    let mut cs=String::from("// <auto-generated/>\n#nullable enable\nusing System;\nusing System.Runtime.InteropServices;\nusing System.Text.Json;\nusing System.Text.Json.Serialization;\nnamespace BiliMusic.Core;\n\npublic sealed class CamelEnum<T>() : JsonStringEnumConverter<T>(JsonNamingPolicy.CamelCase) where T : struct, Enum;\n");
    let mut abi = String::from("internal static class Native {\n");
    for file in ["model", "protocol", "platform/mod", "ffi", "app"] {
        let input = syn::parse_file(&fs::read_to_string(format!("core/src/{file}.rs"))?)?;
        for node in input.items {
            match node {
                Item::Struct(s)
                    if s.attrs
                        .iter()
                        .any(|a| a.to_token_stream().to_string().contains("uniffi :: Record")) =>
                {
                    let name = s.ident.to_string();
                    let args = fields(&s.fields)?;
                    cs += &format!("public sealed record {name}({args});\n");
                    interface.insert(format!("wire:{name}"), wire(&s.attrs, &s.fields));
                    interface.insert(name, args);
                }
                Item::Enum(e)
                    if e.attrs
                        .iter()
                        .any(|a| a.to_token_stream().to_string().contains("uniffi :: Enum")) =>
                {
                    let name = e.ident.to_string();
                    let flat = e.variants.iter().all(|v| matches!(v.fields, Fields::Unit));
                    let camel = e.attrs.iter().any(|a| {
                        a.to_token_stream()
                            .to_string()
                            .contains("rename_all = \"camelCase\"")
                    });
                    if flat {
                        if !camel {
                            cs += &format!(
                                "[JsonConverter(typeof(JsonStringEnumConverter<{name}>))]\n"
                            );
                        } else {
                            cs += &format!("[JsonConverter(typeof(CamelEnum<{name}>))]\n");
                        }
                        cs += &format!("public enum {name} {{ ");
                    } else {
                        cs += "[JsonPolymorphic(TypeDiscriminatorPropertyName = \"kind\")]\n";
                        for v in &e.variants {
                            cs += &format!(
                                "[JsonDerivedType(typeof({name}.{0}), \"{0}\")]\n",
                                v.ident
                            );
                        }
                        cs += &format!("public abstract record {name} {{\n");
                    }
                    interface.insert(format!("wire:{name}"), wire(&e.attrs, &Fields::Unit));
                    for (ordinal, v) in e.variants.into_iter().enumerate() {
                        let key = format!("{name}.{}", v.ident);
                        let before = features.len();
                        annotated(&v.attrs, &key, &mut features)?;
                        require_feature(&key, features.len() > before)?;
                        interface.insert(
                            format!("wire:{key}"),
                            format!("{ordinal} {}", wire(&v.attrs, &v.fields)),
                        );
                        let args = fields(&v.fields)?;
                        if flat {
                            cs += &format!("{}, ", v.ident);
                        } else {
                            cs += &format!(
                                "    public sealed record {}({args}) : {name};\n",
                                v.ident
                            );
                        }
                        interface.insert(key, args);
                    }
                    cs += "}\n";
                }
                Item::Trait(t) => {
                    annotated(&t.attrs, &format!("native:{}", t.ident), &mut features)?
                }
                Item::Impl(i)
                    if i.attrs
                        .iter()
                        .any(|a| a.to_token_stream().to_string().contains("uniffi :: export")) =>
                {
                    for item in i.items {
                        if let syn::ImplItem::Fn(f) = item {
                            interface.insert(
                                format!("MusicCore.{}", f.sig.ident),
                                f.sig.to_token_stream().to_string(),
                            );
                        }
                    }
                }
                Item::Fn(f)
                    if f.attrs
                        .iter()
                        .any(|a| a.to_token_stream().to_string().contains("uniffi :: export")) =>
                {
                    interface.insert(
                        format!("uniffi:{}", f.sig.ident),
                        f.sig.to_token_stream().to_string(),
                    );
                }
                Item::Fn(f) if f.sig.ident.to_string().starts_with("bm_") => {
                    let name = f.sig.ident.to_string();
                    let mut args = vec![];
                    for arg in &f.sig.inputs {
                        let syn::FnArg::Typed(a) = arg else {
                            bail!("unexpected receiver")
                        };
                        let kind = match &*a.ty {
                            Type::Ptr(p) if p.const_token.is_some() => {
                                "[MarshalAs(UnmanagedType.LPUTF8Str)] string".to_owned()
                            }
                            Type::Ptr(_) => "IntPtr".into(),
                            t => ty(t)?,
                        };
                        args.push(format!("{kind} {}", a.pat.to_token_stream()));
                    }
                    let ret = match &f.sig.output {
                        syn::ReturnType::Default => "void".to_string(),
                        syn::ReturnType::Type(_, t) if matches!(**t, Type::Ptr(_)) => {
                            "IntPtr".into()
                        }
                        syn::ReturnType::Type(_, t) => ty(t)?,
                    };
                    abi+=&format!("    [DllImport(\"bilimusic_core\", CallingConvention=CallingConvention.Cdecl, ExactSpelling=true)]\n    internal static extern {ret} {name}({});\n",args.join(", "));
                    interface.insert(name, f.sig.to_token_stream().to_string());
                }
                _ => {}
            }
        }
    }
    ensure!(
        !features.is_empty()
            && interface.contains_key("bm_open")
            && interface.contains_key("Track"),
        "no public API found"
    );
    let mut tests = std::collections::BTreeSet::new();
    for (id, feature) in &features {
        for trigger in &feature.triggers {
            let via = features
                .get(trigger)
                .ok_or_else(|| anyhow!("undeclared action {trigger} for {id}"))?;
            ensure!(
                trigger == id || via.scope == "all" || via.scope == feature.scope,
                "incompatible feature scope for {trigger} and {id}"
            );
        }
        ensure!(
            tests.insert(id.replace('.', "_")),
            "feature {id} has an ambiguous test name"
        );
    }
    cs += &abi;
    cs += "}\n";
    Ok(Schema {
        features,
        interface,
        csharp: cs,
    })
}
pub fn generate() -> Result<()> {
    let schema = read()?;
    fs::create_dir_all("build/bindings/dotnet")?;
    fs::create_dir_all("build/reports")?;
    fs::write("build/bindings/dotnet/Core.g.cs", schema.csharp)?;
    fs::write(
        "build/reports/features.json",
        serde_json::to_string_pretty(&schema.features)?,
    )?;
    fs::write(
        "build/reports/interface.json",
        serde_json::to_string_pretty(&schema.interface)?,
    )?;
    Ok(())
}
pub fn compatible() -> Result<()> {
    let actual = read()?;
    let previous: Interface =
        serde_json::from_str(&fs::read_to_string("tests/contracts/protocol-v1.json")?)?;
    for (key, old) in previous {
        if let Some(id) = key.strip_prefix("feature:") {
            ensure!(
                actual.features.get(id).is_some_and(|f| f.scope == old),
                "missing or changed feature requirement: {id}"
            );
        } else if let Some(id) = key.strip_prefix("triggers:") {
            ensure!(
                actual
                    .features
                    .get(id)
                    .is_some_and(|f| f.triggers.join(",") == old),
                "missing or changed required action: {id}"
            );
        } else {
            ensure!(
                actual.interface.get(&key) == Some(&old),
                "incompatible public API: {key}"
            );
        }
    }
    Ok(())
}
pub fn baseline() -> Result<()> {
    let path = "tests/contracts/protocol-v1.json";
    ensure!(
        !std::path::Path::new(path).exists(),
        "immutable ABI baseline already exists"
    );
    let mut api = read()?;
    for f in api.features.into_values() {
        api.interface.insert(format!("feature:{}", f.id), f.scope);
        api.interface
            .insert(format!("triggers:{}", f.id), f.triggers.join(","));
    }
    fs::write(path, serde_json::to_string_pretty(&api.interface)? + "\n")?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn new_commands_and_sources_require_contracts() {
        assert!(require_feature("Command.ChangePlaybackRate", false).is_err());
        assert!(require_feature("Feed.PersonalMix", false).is_err());
        assert!(require_feature("Command.ChangePlaybackRate", true).is_ok());
        assert!(require_feature("Command.Foreground", false).is_ok());
        let mut known = Features::new();
        let attrs = vec![syn::parse_quote!(#[doc = " @feature example.id"])];
        annotated(&attrs, "Command.Example", &mut known).unwrap();
        assert_eq!(known["example.id"].scope, "all");
        assert!(annotated(&attrs, "Command.Duplicate", &mut known).is_err());
    }

    #[test]
    fn wire_contract_observes_renames_and_field_order() {
        let a: syn::ItemStruct = syn::parse_quote!(
            struct A {
                id: String,
                title: String,
            }
        );
        let b: syn::ItemStruct = syn::parse_quote!(
            struct A {
                #[serde(rename = "song")]
                id: String,
                title: String,
            }
        );
        let c: syn::ItemStruct = syn::parse_quote!(
            struct A {
                title: String,
                id: String,
            }
        );
        assert_ne!(wire(&a.attrs, &a.fields), wire(&b.attrs, &b.fields));
        assert_ne!(wire(&a.attrs, &a.fields), wire(&c.attrs, &c.fields));
    }
}
