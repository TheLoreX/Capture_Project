use tauri::Manager;

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    tauri::Builder::default()
        .invoke_handler(tauri::generate_handler![
            get_debug_mode,
            set_debug_mode,
            get_permissions_status,
            open_overlay_permission_settings,
            set_floating_button,
            set_screen_share,
            get_chatgpt_connection,
            connect_chatgpt,
            disconnect_chatgpt,
            open_chatgpt_usage,
            send_chatgpt_test
        ])
        .plugin(debug_settings_plugin())
        .run(tauri::generate_context!())
        .expect("error while running tauri application");
}

#[derive(serde::Deserialize, serde::Serialize)]
#[serde(rename_all = "camelCase")]
struct DebugModeResponse {
    enabled: bool,
}

#[derive(serde::Serialize)]
#[serde(rename_all = "camelCase")]
struct SetDebugModeArgs {
    enabled: bool,
}

#[derive(serde::Deserialize, serde::Serialize)]
#[serde(rename_all = "camelCase")]
struct PermissionsStatus {
    overlay_permission_granted: bool,
    floating_button_enabled: bool,
    screen_share_active: bool,
    debug_enabled: bool,
    selected_area_set: bool,
}

struct DebugSettingsHandle<R: tauri::Runtime>(tauri::plugin::PluginHandle<R>);

#[tauri::command]
async fn get_debug_mode(app: tauri::AppHandle) -> Result<DebugModeResponse, String> {
    #[cfg(target_os = "android")]
    {
        let plugin = app.state::<DebugSettingsHandle<tauri::Wry>>();
        plugin
            .0
            .run_mobile_plugin("getDebugMode", ())
            .map_err(|error| error.to_string())
    }
    #[cfg(not(target_os = "android"))]
    {
        let _ = app;
        Ok(DebugModeResponse { enabled: false })
    }
}

#[tauri::command]
async fn set_debug_mode(app: tauri::AppHandle, enabled: bool) -> Result<DebugModeResponse, String> {
    #[cfg(target_os = "android")]
    {
        let plugin = app.state::<DebugSettingsHandle<tauri::Wry>>();
        plugin
            .0
            .run_mobile_plugin("setDebugMode", SetDebugModeArgs { enabled })
            .map_err(|error| error.to_string())
    }
    #[cfg(not(target_os = "android"))]
    {
        let _ = app;
        let _ = enabled;
        Ok(DebugModeResponse { enabled: false })
    }
}

#[tauri::command]
async fn get_permissions_status(app: tauri::AppHandle) -> Result<PermissionsStatus, String> {
    #[cfg(target_os = "android")]
    {
        let plugin = app.state::<DebugSettingsHandle<tauri::Wry>>();
        plugin
            .0
            .run_mobile_plugin("getPermissionStatus", ())
            .map_err(|error| error.to_string())
    }
    #[cfg(not(target_os = "android"))]
    {
        let _ = app;
        Ok(PermissionsStatus {
            overlay_permission_granted: false,
            floating_button_enabled: false,
            screen_share_active: false,
            debug_enabled: false,
            selected_area_set: false,
        })
    }
}

#[tauri::command]
async fn set_floating_button(app: tauri::AppHandle, enabled: bool) -> Result<DebugModeResponse, String> {
    #[cfg(target_os = "android")]
    {
        let plugin = app.state::<DebugSettingsHandle<tauri::Wry>>();
        plugin
            .0
            .run_mobile_plugin("setFloatingButton", SetDebugModeArgs { enabled })
            .map_err(|error| error.to_string())
    }
    #[cfg(not(target_os = "android"))]
    {
        let _ = app;
        Ok(DebugModeResponse { enabled: false })
    }
}

#[tauri::command]
async fn open_overlay_permission_settings(app: tauri::AppHandle) -> Result<bool, String> {
    #[cfg(target_os = "android")]
    {
        #[derive(serde::Deserialize)]
        struct Opened { opened: bool }
        let plugin = app.state::<DebugSettingsHandle<tauri::Wry>>();
        plugin
            .0
            .run_mobile_plugin("openOverlayPermissionSettings", ())
            .map(|result: Opened| result.opened)
            .map_err(|error| error.to_string())
    }
    #[cfg(not(target_os = "android"))]
    {
        let _ = app;
        Ok(false)
    }
}

#[tauri::command]
async fn set_screen_share(app: tauri::AppHandle, enabled: bool) -> Result<DebugModeResponse, String> {
    #[cfg(target_os = "android")]
    {
        let plugin = app.state::<DebugSettingsHandle<tauri::Wry>>();
        plugin
            .0
            .run_mobile_plugin("setScreenShare", SetDebugModeArgs { enabled })
            .map_err(|error| error.to_string())
    }
    #[cfg(not(target_os = "android"))]
    {
        let _ = app;
        let _ = enabled;
        Ok(DebugModeResponse { enabled: false })
    }
}

#[derive(serde::Deserialize, serde::Serialize)]
#[serde(rename_all = "camelCase")]
struct ChatGptConnection { connected: bool, email: Option<String> }

#[tauri::command]
async fn get_chatgpt_connection(app: tauri::AppHandle) -> Result<ChatGptConnection, String> {
    #[cfg(target_os = "android")]
    { app.state::<DebugSettingsHandle<tauri::Wry>>().0.run_mobile_plugin("getChatGptConnection", ()).map_err(|e| e.to_string()) }
    #[cfg(not(target_os = "android"))]
    { let _ = app; Ok(ChatGptConnection { connected: false, email: None }) }
}

#[tauri::command]
async fn connect_chatgpt(app: tauri::AppHandle) -> Result<ChatGptConnection, String> {
    #[cfg(target_os = "android")]
    { app.state::<DebugSettingsHandle<tauri::Wry>>().0.run_mobile_plugin("connectChatGpt", ()).map_err(|e| e.to_string()) }
    #[cfg(not(target_os = "android"))]
    { let _ = app; Err("ChatGPT bağlantısı Android'de kullanılabilir.".into()) }
}

#[tauri::command]
async fn disconnect_chatgpt(app: tauri::AppHandle) -> Result<bool, String> {
    #[cfg(target_os = "android")]
    { #[derive(serde::Deserialize)] struct R { disconnected: bool } app.state::<DebugSettingsHandle<tauri::Wry>>().0.run_mobile_plugin("disconnectChatGpt", ()).map(|r: R| r.disconnected).map_err(|e| e.to_string()) }
    #[cfg(not(target_os = "android"))]
    { let _ = app; Ok(false) }
}

#[tauri::command]
async fn open_chatgpt_usage(app: tauri::AppHandle) -> Result<bool, String> {
    #[cfg(target_os = "android")]
    { #[derive(serde::Deserialize)] struct R { opened: bool } app.state::<DebugSettingsHandle<tauri::Wry>>().0.run_mobile_plugin("openChatGptUsage", ()).map(|r: R| r.opened).map_err(|e| e.to_string()) }
    #[cfg(not(target_os = "android"))]
    { let _ = app; Ok(false) }
}

#[derive(serde::Serialize)]
struct ChatGptTestArgs { input: String }
#[derive(serde::Deserialize)]
struct ChatGptTestResponse { text: String }

#[tauri::command]
async fn send_chatgpt_test(app: tauri::AppHandle, input: String) -> Result<String, String> {
    let input = input.trim().to_owned();
    if input.is_empty() { return Err("Gönderilecek metin boş olamaz.".into()); }
    #[cfg(target_os = "android")]
    { app.state::<DebugSettingsHandle<tauri::Wry>>().0.run_mobile_plugin("sendChatGptTest", ChatGptTestArgs { input }).map(|r: ChatGptTestResponse| r.text).map_err(|e| e.to_string()) }
    #[cfg(not(target_os = "android"))]
    { let _ = app; let _ = input; Err("ChatGPT testi Android'de kullanılabilir.".into()) }
}
fn debug_settings_plugin<R: tauri::Runtime>() -> tauri::plugin::TauriPlugin<R> {
    tauri::plugin::Builder::new("debug-settings")
        .setup(|_app, api| {
            #[cfg(target_os = "android")]
            let plugin = api.register_android_plugin(
                "com.loredesk.capture",
                "DebugSettingsPlugin",
            )?;
            #[cfg(target_os = "android")]
            _app.manage(DebugSettingsHandle(plugin));
            Ok(())
        })
        .build()
}
