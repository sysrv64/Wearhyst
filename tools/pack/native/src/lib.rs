// Copyright 2026 kerneldroid (sysrv64) and FastWWF contributors. Apache-2.0.
// Raw resource compiler bridge to the official Google Pack API.
use jni::{objects::{JByteArray, JObject, JObjectArray, JString}, sys::jbyteArray, JNIEnv};
use pack_api::{compile_apk_with_assets, FileResource, Package};
use std::{collections::HashSet, panic::{catch_unwind, AssertUnwindSafe}, ptr};

const MAX_ENTRIES: i32 = 4096;
const MAX_ENTRY: usize = 32 * 1024 * 1024;
const MAX_TOTAL: usize = 64 * 1024 * 1024;
const MAX_APK: usize = 128 * 1024 * 1024;

// Defense in depth; Kotlin also validates paths and policy before calling JNI.
fn safe_component(s: &str) -> bool {
    !s.is_empty() && s != "." && s != ".." && s.bytes().all(|b| b.is_ascii_alphanumeric() || b"_.-".contains(&b))
}

fn compile(env: &mut JNIEnv, manifest: JByteArray, paths: JObjectArray, contents: JObjectArray) -> Result<Vec<u8>, String> {
    let count = env.get_array_length(&paths).map_err(|e| e.to_string())?;
    if count <= 0 || count > MAX_ENTRIES || env.get_array_length(&contents).map_err(|e| e.to_string())? != count {
        return Err("Invalid native input array count".into());
    }
    let manifest = env.convert_byte_array(&manifest).map_err(|e| e.to_string())?;
    if manifest.is_empty() || manifest.len() > MAX_ENTRY { return Err("Invalid manifest size".into()); }
    let mut total = manifest.len();
    let mut names = HashSet::new();
    let mut resources = Vec::with_capacity(count as usize);
    let mut assets = Vec::new();
    for i in 0..count {
        let name_obj = env.get_object_array_element(&paths, i).map_err(|e| e.to_string())?;
        let name_j = JString::from(name_obj);
        let name: String = env.get_string(&name_j).map_err(|e| e.to_string())?.into();
        env.delete_local_ref(name_j).map_err(|e| e.to_string())?;
        let parts: Vec<&str> = name.split('/').collect();
        if name.len() > 240 || parts.iter().any(|s| !safe_component(s)) || !names.insert(name.clone()) {
            return Err("Unsafe or duplicate resource path".into());
        }
        let data_obj = env.get_object_array_element(&contents, i).map_err(|e| e.to_string())?;
        let data_arr = JByteArray::from(data_obj);
        let len = env.get_array_length(&data_arr).map_err(|e| e.to_string())? as usize;
        if len > MAX_ENTRY || total.checked_add(len).filter(|x| *x <= MAX_TOTAL).is_none() {
            return Err("Native resource size exceeds bounds".into());
        }
        total += len;
        let bytes = env.convert_byte_array(&data_arr).map_err(|e| e.to_string())?;
        env.delete_local_ref(data_arr).map_err(|e| e.to_string())?;
        if parts[0] == "assets" && parts.len() >= 2 {
            assets.push((name.clone(), bytes));
        } else if parts[0] == "res" && parts.len() == 3 {
            let subdir = parts[1];
            let qualifier_ok = subdir.len() == 9 && subdir.starts_with("values-") && subdir.as_bytes()[7..].iter().all(|b| b.is_ascii_lowercase());
            if !matches!(subdir, "drawable" | "drawable-nodpi" | "font" | "raw" | "xml" | "values") && !qualifier_ok {
                return Err(format!("Unsupported resource qualifier: {subdir}"));
            }
            resources.push(FileResource::new(subdir.into(), parts[2].into(), bytes));
        } else { return Err("Resource path outside package".into()); }
    }
    let package = Package { android_manifest: manifest, resources };
    let apk = compile_apk_with_assets(&package, &assets).map_err(|e| format!("Pack compilation failed: {e}"))?;
    if apk.is_empty() || apk.len() > MAX_APK { return Err("Pack output exceeds bounds".into()); }
    Ok(apk)
}

#[no_mangle]
pub extern "system" fn Java_studio_sysrv_fastwwf_pack_NativePackCompiler_nativeCompile(
    mut env: JNIEnv, _this: JObject, manifest: JByteArray, paths: JObjectArray, contents: JObjectArray,
) -> jbyteArray {
    let result = catch_unwind(AssertUnwindSafe(|| compile(&mut env, manifest, paths, contents)));
    match result {
        Ok(Ok(bytes)) => match env.byte_array_from_slice(&bytes) {
            Ok(arr) => arr.into_raw(),
            Err(_) => { let _ = env.throw_new("java/lang/IllegalStateException", "Could not allocate compiled APK"); ptr::null_mut() }
        },
        Ok(Err(message)) => { let _ = env.throw_new("java/lang/IllegalStateException", message.chars().take(512).collect::<String>()); ptr::null_mut() },
        Err(_) => { let _ = env.throw_new("java/lang/IllegalStateException", "Pack rejected malformed resources"); ptr::null_mut() },
    }
}
