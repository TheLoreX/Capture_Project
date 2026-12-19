package com.loredesk.capture

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.content.Intent
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import app.tauri.plugin.JSObject
import org.json.JSONObject
import org.json.JSONArray
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URL
import java.net.URLEncoder
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec

internal class ChatGptOAuthManager(private val context: Context) {
  private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
  private val activity: Activity get() = context as? Activity ?: error("ChatGPT girişini başlatmak için Activity gerekiyor.")

  fun status(): JSObject {
    val credential = readCredential()
    return JSObject().apply {
      put("connected", credential != null)
      credential?.optString("email")?.takeIf { it.isNotBlank() }?.let { put("email", it) }
    }
  }

  fun disconnect() {
    prefs.edit().remove(CREDENTIAL).commit()
  }

  fun connect(): JSObject {
    val previous = readCredential()
    val hostId = prefs.getString(HOST_ID, null) ?: "urn:uuid:${UUID.randomUUID()}".also {
      check(prefs.edit().putString(HOST_ID, it).commit()) { "Cihaz kimliği kaydedilemedi." }
    }
    val state = randomToken()
    val nonce = randomToken()
    val verifier = randomToken(48)
    val challenge = b64(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(UTF8)))
    val server = ServerSocket()
    server.reuseAddress = true
    try { server.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 1455)) }
    catch (_: Exception) { server.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0)) }
    server.soTimeout = 300_000
    server.use {
      val redirect = "http://127.0.0.1:${server.localPort}/auth/callback"
      val clientId = previous?.optString("clientId")?.takeIf { it.isNotBlank() } ?: "dynamic_agent_client"
      val query = linkedMapOf(
        "client_id" to clientId,
        "response_type" to "code",
        "redirect_uri" to redirect,
        "scope" to "openid profile email offline_access resource.invoke chatgpt.tokens.use.direct",
        "resource" to "https://api.openai.com/v1",
        "state" to state,
        "nonce" to nonce,
        "code_challenge_method" to "S256",
        "code_challenge" to challenge,
        "ext_agent_host_id" to hostId
      )
      if (previous == null) query["agent_name_hint"] = "Capture"
      else previous.optString("idToken").takeIf { it.isNotBlank() }?.let { query["id_token_hint"] = it }
      val authUrl = "https://auth.openai.com/api/accounts/authorize?" + query.entries.joinToString("&") {
        "${enc(it.key)}=${enc(it.value)}"
      }
      val launchError = arrayOfNulls<Throwable>(1)
      val launched = CountDownLatch(1)
      activity.runOnUiThread {
        try { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(authUrl))) }
        catch (t: Throwable) { launchError[0] = t }
        finally { launched.countDown() }
      }
      check(launched.await(10, TimeUnit.SECONDS)) { "Tarayıcı açılamadı." }
      launchError[0]?.let { throw IllegalStateException("ChatGPT giriş sayfası açılamadı.", it) }
      val callback = awaitCallback(server)
      check(callback.optString("state") == state) { "OAuth state doğrulanamadı." }
      callback.optString("error").takeIf { it.isNotBlank() }?.let { throw IllegalStateException("ChatGPT girişi reddedildi: $it") }
      val code = callback.optString("code")
      check(code.isNotBlank()) { "OAuth callback kod içermiyor." }
      val issuedClientId = callback.optString("client_id").ifBlank { previous?.optString("clientId").orEmpty() }
      check(issuedClientId.isNotBlank() && issuedClientId != "dynamic_agent_client") { "OpenAI istemci kaydı alınamadı." }
      if (previous != null) check(issuedClientId == previous.optString("clientId")) { "Dönen istemci kimliği kayıtlı hesapla eşleşmiyor." }
      val token = exchange(code, issuedClientId, verifier, redirect)
      val grantedScopes = token.optString("scope").split(' ').toSet()
      check("chatgpt.tokens.use.direct" in grantedScopes) { "ChatGPT plan kullanım izni verilmedi. Yeniden bağlanıp bu izne izin ver." }
      val idToken = token.optString("id_token")
      val identity = validateIdToken(idToken, issuedClientId, nonce)
      if (previous != null) check(identity.getString("sub") == previous.getString("subject")) { "Bağlanan ChatGPT hesabı beklenen hesap değil." }
      val credential = JSONObject()
        .put("clientId", issuedClientId)
        .put("hostId", hostId)
        .put("email", identity.optString("email"))
        .put("subject", identity.getString("sub"))
        .put("idToken", idToken)
        .put("accessToken", token.getString("access_token"))
        .put("refreshToken", token.getString("refresh_token"))
        .put("expiresIn", token.optLong("expires_in"))
        .put("scopes", grantedScopes.joinToString(" "))
        .put("savedAt", System.currentTimeMillis())
      writeCredential(credential)
      return JSObject().apply { put("connected", true); put("email", identity.optString("email")) }
    }
  }

  fun streamWordResponse(word: String, onDelta: (String) -> Unit): String {
    var credential = readCredential() ?: error("ChatGPT hesabı bağlı değil.")
    val expiry = credential.optLong("savedAt") + credential.optLong("expiresIn") * 1000L - 60_000L
    if (System.currentTimeMillis() >= expiry) {
      credential = refreshCredential(credential)
    }
    val accessToken = credential.getString("accessToken")
    val modelConnection = URL("https://api.openai.com/v1/models").openConnection() as java.net.HttpURLConnection
    modelConnection.connectTimeout = 12_000
    modelConnection.readTimeout = 20_000
    modelConnection.setRequestProperty("Authorization", "Bearer $accessToken")
    val modelsStream = if (modelConnection.responseCode in 200..299) modelConnection.inputStream else modelConnection.errorStream
    val modelsBody = modelsStream.bufferedReader(UTF8).use { it.readText() }
    check(modelConnection.responseCode in 200..299) { "Model listesi alınamadı: ${apiError(modelsBody)}" }
    val models = JSONObject(modelsBody).optJSONArray("models") ?: JSONArray()
    var model = ""
    for (index in 0 until models.length()) {
      val item = models.optJSONObject(index) ?: continue
      if (item.optString("visibility") == "list") { model = item.optString("slug"); if (model.isNotBlank()) break }
    }
    check(model.isNotBlank()) { "Bu ChatGPT hesabında kullanılabilir model bulunamadı." }

    val requestBody = JSONObject()
      .put("model", model)
      .put("input", JSONArray().put(JSONObject().put("role", "user").put("content", word)))
      .put("store", false)
      .put("stream", true)
    val connection = URL("https://api.openai.com/v1/responses").openConnection() as java.net.HttpURLConnection
    connection.requestMethod = "POST"
    connection.connectTimeout = 15_000
    connection.readTimeout = 120_000
    connection.doOutput = true
    connection.setRequestProperty("Authorization", "Bearer $accessToken")
    connection.setRequestProperty("Content-Type", "application/json")
    connection.setRequestProperty("Accept", "text/event-stream")
    connection.outputStream.use { it.write(requestBody.toString().toByteArray(UTF8)) }
    check(connection.responseCode in 200..299) {
      val errorBody = connection.errorStream?.bufferedReader(UTF8)?.use { it.readText() }.orEmpty()
      apiError(errorBody, connection.responseCode)
    }
    var completed = false
    var eventType = ""
    val reader = BufferedReader(InputStreamReader(connection.inputStream, UTF8))
    reader.useLines { lines ->
      lines.forEach { line ->
        if (line.startsWith("event:")) eventType = line.removePrefix("event:").trim()
        if (!line.startsWith("data:")) return@forEach
        val data = line.removePrefix("data:").trim()
        if (data.isBlank() || data == "[DONE]") return@forEach
        val event = JSONObject(data)
        val type = event.optString("type", eventType)
        when (type) {
          "response.output_text.delta" -> onDelta(event.optString("delta"))
          "response.completed" -> completed = true
          "response.failed", "response.incomplete", "error" -> error(apiError(event.toString()))
        }
      }
    }
    check(completed) { "Yanıt tamamlanmadan bağlantı kesildi." }
    return model
  }

  private fun refreshCredential(old: JSONObject): JSONObject {
    val body = linkedMapOf(
      "grant_type" to "refresh_token",
      "client_id" to old.getString("clientId"),
      "refresh_token" to old.getString("refreshToken"),
      "resource" to "https://api.openai.com/v1"
    ).entries.joinToString("&") { "${enc(it.key)}=${enc(it.value)}" }
    val connection = URL("https://auth.openai.com/api/accounts/oauth/token").openConnection() as java.net.HttpURLConnection
    connection.requestMethod = "POST"
    connection.connectTimeout = 12_000
    connection.readTimeout = 20_000
    connection.doOutput = true
    connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
    connection.outputStream.use { it.write(body.toByteArray(UTF8)) }
    val response = if (connection.responseCode in 200..299) connection.inputStream else connection.errorStream
    val responseText = response.bufferedReader(UTF8).use { it.readText() }
    check(connection.responseCode in 200..299) { "ChatGPT oturumu yenilenemedi: ${apiError(responseText, connection.responseCode)}" }
    val refreshed = JSONObject(responseText)
    val updated = JSONObject(old.toString())
      .put("accessToken", refreshed.getString("access_token"))
      .put("refreshToken", refreshed.optString("refresh_token", old.getString("refreshToken")))
      .put("expiresIn", refreshed.optLong("expires_in"))
      .put("savedAt", System.currentTimeMillis())
    writeCredential(updated)
    return updated
  }

  private fun apiError(body: String, status: Int? = null): String {
    val json = runCatching { JSONObject(body) }.getOrNull()
    val error = json?.optJSONObject("error")
    val code = error?.optString("code")?.takeIf { it.isNotBlank() }
    val message = error?.optString("message")?.takeIf { it.isNotBlank() }
    return listOfNotNull(status?.let { "HTTP $it" }, code, message).joinToString(": ").ifBlank { "İstek başarısız oldu." }
  }

  private fun awaitCallback(server: ServerSocket): JSONObject {
    while (true) {
      server.accept().use { socket ->
        socket.soTimeout = 10_000
        val reader = BufferedReader(InputStreamReader(socket.getInputStream(), UTF8))
        val firstLine = reader.readLine().orEmpty()
        while (reader.readLine()?.isNotEmpty() == true) { }
        val target = firstLine.split(' ').getOrNull(1).orEmpty()
        val uri = Uri.parse("http://127.0.0.1$target")
        val response = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nConnection: close\r\n\r\n<html><meta name='viewport' content='width=device-width'><body style='font:16px sans-serif;padding:32px'>Capture bağlantısı alındı. Bu pencereyi kapatıp uygulamaya dön.</body></html>"
        socket.getOutputStream().write(response.toByteArray(UTF8))
        if (uri.path != "/auth/callback") continue
        return JSONObject().apply {
          uri.queryParameterNames.forEach { key -> put(key, uri.getQueryParameter(key) ?: "") }
        }
      }
    }
  }

  private fun exchange(code: String, clientId: String, verifier: String, redirect: String): JSONObject {
    val body = linkedMapOf(
      "grant_type" to "authorization_code", "client_id" to clientId,
      "code" to code, "code_verifier" to verifier,
      "redirect_uri" to redirect, "resource" to "https://api.openai.com/v1"
    ).entries.joinToString("&") { "${enc(it.key)}=${enc(it.value)}" }
    val connection = URL("https://auth.openai.com/api/accounts/oauth/token").openConnection() as java.net.HttpURLConnection
    connection.requestMethod = "POST"; connection.connectTimeout = 15_000; connection.readTimeout = 20_000
    connection.doOutput = true; connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
    connection.outputStream.use { it.write(body.toByteArray(UTF8)) }
    val stream = if (connection.responseCode in 200..299) connection.inputStream else connection.errorStream
    val text = stream.bufferedReader(UTF8).use { it.readText() }
    if (connection.responseCode !in 200..299) {
      val errorJson = runCatching { JSONObject(text) }.getOrNull()
      val errorValue = errorJson?.opt("error")
      val errorCode = when (errorValue) {
        is JSONObject -> errorValue.optString("code").ifBlank { errorValue.optString("type") }
        is String -> errorValue
        else -> ""
      }
      val description = errorJson?.optString("error_description")?.takeIf { it.isNotBlank() }
        ?: (errorValue as? JSONObject)?.optString("message")?.takeIf { it.isNotBlank() }
        ?: errorJson?.optString("message")?.takeIf { it.isNotBlank() }
      val details = listOfNotNull("HTTP ${connection.responseCode}", errorCode.takeIf { it.isNotBlank() }, description?.take(500)).joinToString(": ")
      android.util.Log.e("CaptureChatGPT", "Token exchange rejected: $details")
      throw IllegalStateException("OpenAI token değişimi başarısız: $details")
    }
    return JSONObject(text)
  }

  private fun validateIdToken(jwt: String, clientId: String, nonce: String): JSONObject {
    val parts = jwt.split('.')
    check(parts.size == 3) { "ID token biçimi geçersiz." }
    val header = JSONObject(String(Base64.decode(parts[0], Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING), UTF8))
    check(header.optString("alg") == "RS256") { "ID token imza algoritması desteklenmiyor." }
    val keys = JSONObject(URL("https://auth.openai.com/.well-known/jwks.json").openConnection().apply {
      connectTimeout = 10_000; readTimeout = 10_000
    }.getInputStream().bufferedReader(UTF8).use { it.readText() })
    val key = (keys.getJSONArray("keys")).firstMatching(header.optString("kid"))
    val modulus = java.math.BigInteger(1, Base64.decode(key.getString("n"), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING))
    val exponent = java.math.BigInteger(1, Base64.decode(key.getString("e"), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING))
    val publicKey = KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(modulus, exponent))
    val verifier = Signature.getInstance("SHA256withRSA")
    verifier.initVerify(publicKey); verifier.update("${parts[0]}.${parts[1]}".toByteArray(UTF8))
    check(verifier.verify(Base64.decode(parts[2], Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING))) { "ID token imzası geçersiz." }
    val claims = JSONObject(String(Base64.decode(parts[1], Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING), UTF8))
    check(claims.optString("iss") == "https://auth.openai.com") { "ID token issuer doğrulanamadı." }
    val aud = claims.opt("aud")
    check(if (aud is JSONArray) (0 until aud.length()).any { aud.optString(it) == clientId } else aud == clientId) { "ID token audience doğrulanamadı." }
    check(claims.optLong("exp") > System.currentTimeMillis() / 1000) { "ID token süresi dolmuş." }
    check(claims.optString("nonce") == nonce && claims.optString("sub").isNotBlank()) { "ID token nonce/subject doğrulanamadı." }
    return claims
  }

  private fun JSONArray.firstMatching(kid: String): JSONObject {
    for (i in 0 until length()) optJSONObject(i)?.takeIf { it.optString("kid") == kid }?.let { return it }
    error("OpenAI imza anahtarı bulunamadı.")
  }

  private fun readCredential(): JSONObject? {
    return try {
      val packed = prefs.getString(CREDENTIAL, null) ?: return null
      val parts = packed.split(':', limit = 2)
      val cipher = Cipher.getInstance("AES/GCM/NoPadding")
      cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)))
      JSONObject(String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), UTF8))
    } catch (_: Exception) { null }
  }

  private fun writeCredential(value: JSONObject) {
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, secretKey())
    val encrypted = Base64.encodeToString(cipher.doFinal(value.toString().toByteArray(UTF8)), Base64.NO_WRAP)
    val iv = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
    check(prefs.edit().putString(CREDENTIAL, "$iv:$encrypted").commit()) { "ChatGPT bağlantısı güvenli kaydedilemedi." }
  }

  private fun secretKey(): java.security.Key {
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    (store.getKey(KEY_ALIAS, null) as? java.security.Key)?.let { return it }
    val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
    generator.init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
      .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setRandomizedEncryptionRequired(true).build())
    return generator.generateKey()
  }

  private fun randomToken(bytes: Int = 32): String = ByteArray(bytes).also { SecureRandom().nextBytes(it) }.let(::b64)
  private fun b64(value: ByteArray) = Base64.encodeToString(value, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
  private fun enc(value: String) = URLEncoder.encode(value, "UTF-8")

  companion object {
    private const val PREFS = "capture-chatgpt-auth"
    private const val CREDENTIAL = "credential-encrypted"
    private const val HOST_ID = "host-id"
    private const val KEY_ALIAS = "capture-chatgpt-oauth-v1"
    private val UTF8 = StandardCharsets.UTF_8
  }
}
