import { useCallback, useEffect, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import "./App.css";

type PermissionStatus = {
  overlayPermissionGranted: boolean;
  floatingButtonEnabled: boolean;
  screenShareActive: boolean;
  debugEnabled: boolean;
  selectedAreaSet: boolean;
  chatGptConnected: boolean;
  chatGptEmail: string | null;

};

type ToggleProps = {
  checked: boolean;
  disabled?: boolean;
  label: string;
  onChange: () => void;
};

const errorText = (error: unknown) => error instanceof Error ? error.message : String(error);

function Toggle({ checked, disabled, label, onChange }: ToggleProps) {
  return (
    <button
      className={`switch${checked ? " is-on" : ""}`}
      type="button"
      role="switch"
      aria-checked={checked}
      aria-label={label}
      disabled={disabled}
      onClick={onChange}
    >
      <span className="switch-thumb" />
    </button>
  );
}

function App() {
  const [status, setStatus] = useState<PermissionStatus>({
    overlayPermissionGranted: false,
    floatingButtonEnabled: false,
    screenShareActive: false,
    debugEnabled: false,
    selectedAreaSet: false,
    chatGptConnected: false,
    chatGptEmail: null,

  });
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [testInput, setTestInput] = useState("");
  const [testReply, setTestReply] = useState("");
  const [testQuestion, setTestQuestion] = useState("");
  const [sendingTest, setSendingTest] = useState(false);

  const refreshStatus = useCallback(async () => {
    try {
      const [current, account] = await Promise.all([
        invoke<Omit<PermissionStatus, "chatGptConnected" | "chatGptEmail">>("get_permissions_status"),
        invoke<{ connected: boolean; email: string | null }>("get_chatgpt_connection"),
      ]);
      setStatus({ ...current, chatGptConnected: account.connected, chatGptEmail: account.email });
      setError(null);
    } catch (reason) {
      setError(`Ayarlar okunamadı: ${errorText(reason)}`);
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void refreshStatus();
    const refreshOnReturn = () => { void refreshStatus(); };
    window.addEventListener("focus", refreshOnReturn);
    document.addEventListener("visibilitychange", refreshOnReturn);
    return () => {
      window.removeEventListener("focus", refreshOnReturn);
      document.removeEventListener("visibilitychange", refreshOnReturn);
    };
  }, [refreshStatus]);

  const updateToggle = async (key: string, command: string, enabled: boolean) => {
    if (busy) return;
    setBusy(key);
    setError(null);
    setStatus((current) => ({
      ...current,
      [key]: enabled,
    }));
    try {
      const result = await invoke<{ enabled: boolean }>(command, { enabled });
      if (key === "screenShareActive" && enabled) return;
      setStatus((current) => ({ ...current, [key]: result.enabled }));
    } catch (reason) {
      setError(`Ayar değiştirilemedi: ${errorText(reason)}`);
      await refreshStatus();
    } finally {
      setBusy("");
    }
  };

  const connectChatGpt = async () => {
    if (busy) return;
    if (status.chatGptConnected) {
      setBusy("chatgpt");
      try {
        await invoke("disconnect_chatgpt");
        setStatus((current) => ({ ...current, chatGptConnected: false, chatGptEmail: null }));
      } catch (reason) { setError(`Bağlantı kesilemedi: ${errorText(reason)}`); }
      finally { setBusy(""); }
      return;
    }
    setBusy("chatgpt");
    setError(null);
    try {
      const connected = await invoke<{ connected: boolean; email: string | null }>("connect_chatgpt");
      setStatus((current) => ({ ...current, chatGptConnected: connected.connected, chatGptEmail: connected.email }));
    } catch (reason) { setError(`ChatGPT bağlantısı kurulamadı: ${errorText(reason)}`); }
    finally { setBusy(""); }
  };
  const sendChatGptTest = async () => {
    if (!status.chatGptConnected || sendingTest || !testInput.trim()) return;
    setSendingTest(true);
    setTestReply("");
    setTestQuestion(testInput.trim());
    setError(null);
    try {
      const reply = await invoke<string>("send_chatgpt_test", { input: testInput.trim() });
      setTestReply(reply);
    } catch (reason) {
      setError(`ChatGPT test isteği başarısız: ${errorText(reason)}`);
    } finally {
      setSendingTest(false);
    }
  };
  const openOverlayPermissionSettings = async () => {
    if (busy) return;
    setBusy("overlayPermissionGranted");
    setError(null);
    try {
      await invoke("open_overlay_permission_settings");
    } catch (reason) {
      setError(`İzin ayarları açılamadı: ${errorText(reason)}`);
    } finally {
      setBusy("");
    }
  };

  return (
    <main className="settings-screen">
      <header className="app-bar">
        <div className="brand-lockup"><div className="brand-icon" aria-hidden="true">C</div><span>Capture</span></div>
        <span className="page-label">AYARLAR</span>
      </header>

      <section className="settings-content" aria-labelledby="page-title">
        <div className="page-heading">
          <p className="eyebrow">EKRAN METNİ</p>
          <h1 id="page-title">Ayarlar</h1>
          <p className="page-description">Yüzen düğme, ekran yakalama ve OCR görünümünü yönet.</p>
        </div>

        <section className="settings-card floating-card" aria-labelledby="floating-title">
          <div className="section-heading floating-heading">
            <div className="floating-title-group">
              <p className="setting-kicker">GÖRÜNÜRLÜK</p>
              <div className="floating-title-row">
                <div className="floating-title-copy">
                  <h2 id="floating-title">Yüzen düğme</h2>
                  <p className="floating-card-description">Ekranın üzerinde duran Capture düğmesini göster veya gizle.</p>
                </div>
                <Toggle checked={status.floatingButtonEnabled} disabled={loading || busy === "floatingButtonEnabled" || !status.overlayPermissionGranted} label="Yüzen düğmeyi göster veya gizle" onChange={() => void updateToggle("floatingButtonEnabled", "set_floating_button", !status.floatingButtonEnabled)} />
              </div>
            </div>
          </div>
          {!status.overlayPermissionGranted && <p className="setting-feedback">Önce İzinler kartından “Diğer uygulaların üzerinde göster” iznini ver.</p>}
        </section>

        <section className="settings-card chatgpt-card" aria-labelledby="chatgpt-title">
          <div className="section-heading chatgpt-card-heading">
            <div>
              <p className="setting-kicker">CHATGPT</p>
              <h2 id="chatgpt-title">Hesap bağlantısı</h2>
            </div>
            <span className={`chatgpt-connection-status${status.chatGptConnected ? " connected" : ""}`}>{status.chatGptConnected ? status.chatGptEmail ?? "Bağlı" : "Bağlı değil"}</span>
          </div>
          <p className="chatgpt-description">{status.chatGptConnected ? "Bağlantı hazır. OCR çerçevesinde dokunduğun kelime ChatGPT ye gönderilir; yanıt popup ta görünür." : "OCR ile seçtiğin kelimeyi ChatGPT ye gönder, yanıtı Capture içinde al."}</p>
          <div className="chatgpt-actions"><button className="chatgpt-connect-button" type="button" disabled={busy === "chatgpt"} onClick={() => void connectChatGpt()}>{busy === "chatgpt" ? "Bağlanıyor…" : status.chatGptConnected ? "Bağlantıyı kes" : "Continue with ChatGPT"}</button>{status.chatGptConnected && <button className="chatgpt-manage-button" type="button" onClick={() => void invoke("open_chatgpt_usage")}>Kullanımı yönet</button>}</div>{!status.chatGptConnected && <p className="chatgpt-setup-note">Hesabını bağla; bağlantıdan sonra yakalama sırasında tekrar giriş gerekmez.</p>}
          {status.chatGptConnected && <div className="chatgpt-test">
            <label htmlFor="chatgpt-test-input">Bağlantıyı test et</label>
            <textarea id="chatgpt-test-input" value={testInput} onChange={(event) => setTestInput(event.target.value)} placeholder="ChatGPT'ye gönderilecek metin" rows={3} />
            <button className="chatgpt-connect-button" type="button" disabled={!testInput.trim() || sendingTest} onClick={() => void sendChatGptTest()}>{sendingTest ? "Gönderiliyor…" : "Send"}</button>
            {(sendingTest || testReply) && <section className={`chatgpt-response${sendingTest ? " is-loading" : ""}`} aria-live="polite" aria-busy={sendingTest}>
              <div className="chatgpt-response-heading">
                <span className="chatgpt-response-mark" aria-hidden="true">✦</span>
                <div><h3>ChatGPT yanıtı</h3><span>{sendingTest ? "Yanıt bekleniyor" : "Test yanıtı"}</span></div>
                {!sendingTest && <span className="chatgpt-response-ready">Hazır</span>}
              </div>
              <p className="chatgpt-response-question">“{testQuestion}”</p>
              {sendingTest ? <div className="chatgpt-response-loading"><span /><span /><span /></div> : <p className="chatgpt-response-text">{testReply}</p>}
            </section>}
          </div>}
        </section>
        <section className="settings-card permission-card" aria-labelledby="permission-title">
          <div className="section-heading">
            <div className="permission-heading"><h2 id="permission-title">İzinler</h2></div>
            <span className={`permission-indicator${status.overlayPermissionGranted ? " granted" : ""}`} aria-hidden="true" />
          </div>

          <div className="permission-row">
            <div className="setting-copy">
              <h3>Diğer uygulamaların üzerinde göster</h3>
              <p>{status.overlayPermissionGranted ? "Yüzen düğmenin kullanabileceği erişim açık." : "Yüzen düğmeyi göstermek için bu erişimi ver."}</p>
            </div>
            <Toggle checked={status.overlayPermissionGranted} disabled={loading || busy === "overlayPermissionGranted"} label="Diğer uygulamaların üzerinde gösterme izni" onChange={() => void openOverlayPermissionSettings()} />
          </div>

          <div className="permission-row">
            <div className="setting-copy">
              <h3>Ekran paylaşımı</h3>
              <p>{status.screenShareActive ? "Oturum açık; alanı tekrar seçerken izin sorulmaz." : "Alan seçmeden önce oturumu başlatıp Android onayını ver."}</p>
            </div>
            <Toggle checked={status.screenShareActive} disabled={loading || busy === "screenShareActive"} label="Ekran paylaşımını aç veya kapat" onChange={() => void updateToggle("screenShareActive", "set_screen_share", !status.screenShareActive)} />
          </div>

          <p className="permission-note">Android ekran paylaşımı onayını kalıcı olarak saklamaz. Açık oturum yeniden kullanılır; oturum kapanırsa Android tekrar onay ister.</p>
        </section>

        <section className="settings-card debug-card" aria-labelledby="debug-title">
          <div className="setting-row">
            <div className="setting-copy">
              <span className="setting-kicker">GELİŞTİRİCİ</span>
              <h2 id="debug-title">OCR hata ayıklama</h2>
              <p>OCR kelime outline’larını, dokunma noktasını ve eşleşen kelimeyi çerçevede göster.</p>
            </div>
            <Toggle checked={status.debugEnabled} disabled={loading || busy === "debugEnabled"} label="OCR hata ayıklamayı aç veya kapat" onChange={() => void updateToggle("debugEnabled", "set_debug_mode", !status.debugEnabled)} />
          </div>
          {status.debugEnabled && (
            <div className="debug-guide">
              <div className="guide-divider" />
              {!status.selectedAreaSet && <p className="guide-hint">Debug görünümü, yüzen düğmeden bir alan seçilene kadar bekleyecek.</p>}
              <p className="guide-title">Çerçevedeki işaretler</p>
              <ul className="legend-list">
                <li><span className="legend-mark detected" /> OCR’ın bulduğu kelime kutuları</li>
                <li><span className="legend-mark tapped" /> Son dokunma noktası</li>
                <li><span className="legend-mark selected" /> Dokunmayla eşleşen kelime</li>
              </ul>
            </div>
          )}
        </section>

        {error && <p className="setting-feedback error" role="status">{error}</p>}
        {loading && <p className="setting-feedback">Android izinleri okunuyor…</p>}

      </section>

      <footer className="settings-footer"><span>Capture</span><span>Android için geliştiriliyor</span></footer>
    </main>
  );
}

export default App;
