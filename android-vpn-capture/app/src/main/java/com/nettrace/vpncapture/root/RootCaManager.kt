package com.nettrace.vpncapture.root

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.security.KeyChain
import android.util.Base64
import org.bouncycastle.asn1.DERUTF8String
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x500.X500NameBuilder
import org.bouncycastle.asn1.x500.style.BCStyle
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.ExtendedKeyUsage
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.asn1.x509.KeyPurposeId
import org.bouncycastle.asn1.x509.KeyUsage
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509ExtensionUtils
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.math.BigInteger
import java.net.InetAddress
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

object RootCaManager {
    private const val PREF_ROOT = "nettrace_root_prefs"
    private const val KEY_ROOT_HTTPS_ENABLED = "root_https_enabled"
    private const val KEY_AUTO_BYPASS_PINNED = "auto_bypass_pinned"
    private const val KEY_LOCAL_CONFIG_ENABLED = "local_config_enabled"

    private const val CA_FILE_NAME = "nettrace_ca.p12"
    private const val CA_ALIAS = "nettrace_ca"
    private val CA_PASSWORD = charArrayOf('n', 'e', 't', 't', 'r', 'a', 'c', 'e')

    private val lock = Any()
    private val random = SecureRandom()
    private val bcProvider = BouncyCastleProvider()

    private var cachedCaKey: PrivateKey? = null
    private var cachedCaCert: X509Certificate? = null
    private var cachedCaX500Name: X500Name? = null
    private var cachedLeafKeyPair: KeyPair? = null

    @Volatile
    private var suMountedCaVerified: Boolean = false

    @Volatile
    private var lastDetectedHasRoot: Boolean? = null

    fun cachedHasRoot(): Boolean = lastDetectedHasRoot == true

    private fun ensureLeafKeyPair(): KeyPair = synchronized(lock) {
        cachedLeafKeyPair?.let { return it }
        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048, random)
        val kp = kpg.generateKeyPair()
        cachedLeafKeyPair = kp
        kp
    }

    private val hostSslCache = object : LinkedHashMap<String, SSLContext>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SSLContext>?): Boolean {
            return size > 96
        }
    }

    data class RootStatus(
        val hasRoot: Boolean,
        val suDetail: String,
        val systemCaInstalled: Boolean,
        val apexCaInstalled: Boolean,
        val magiskModuleInstalled: Boolean,
        val userCaInstalled: Boolean,
        val caHashFile: String
    )

    data class RootActionResult(
        val success: Boolean,
        val message: String
    )

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREF_ROOT, Context.MODE_PRIVATE)

    fun isRootHttpsEnabled(context: Context): Boolean {
        val p = prefs(context)
        return p.getBoolean(KEY_ROOT_HTTPS_ENABLED, true)
    }

    fun setRootHttpsEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ROOT_HTTPS_ENABLED, enabled).apply()
    }

    fun isAutoBypassPinnedEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_AUTO_BYPASS_PINNED, true)
    }

    fun setAutoBypassPinnedEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_BYPASS_PINNED, enabled).apply()
    }

    fun isLocalConfigRelayEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_LOCAL_CONFIG_ENABLED, false)
    }

    fun setLocalConfigRelayEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit()
            .putBoolean(KEY_LOCAL_CONFIG_ENABLED, enabled)
            .apply()
    }

    fun runRootScript(script: String, timeoutSec: Long = 10L): Pair<Boolean, String> {
        val out = runSuCommand(script, timeoutSec = timeoutSec, preferMountMaster = true)
        val ok = out.exitCode == 0
        val msg = out.stdout.ifBlank { out.stderr }
        return ok to msg
    }

    fun isSystemCaPresentOnDevice(context: Context): Boolean {
        val hashName = getCaHashFileName(context)
        return suMountedCaVerified ||
            File("/system/etc/security/cacerts/$hashName").exists() ||
            File("/apex/com.android.conscrypt/cacerts/$hashName").exists()
    }

    fun isUserCaInstalled(context: Context): Boolean {
        return try {
            val (_, caCert) = ensureCa(context)
            val expectedDer = caCert.encoded
            val ks = KeyStore.getInstance("AndroidCAStore")
            ks.load(null, null)
            val aliases = ks.aliases()
            while (aliases.hasMoreElements()) {
                val alias = aliases.nextElement()
                if (alias.startsWith("user:")) {
                    val cert = ks.getCertificate(alias) as? X509Certificate
                    if (cert != null && cert.encoded.contentEquals(expectedDer)) {
                        return true
                    }
                }
            }
            false
        } catch (_: Exception) {
            false
        }
    }

    fun isAnyCaInstalled(context: Context): Boolean {
        return isSystemCaPresentOnDevice(context) || isUserCaInstalled(context)
    }

    fun buildUserCaInstallIntent(context: Context): Intent {
        val (_, cert) = ensureCa(context)
        @Suppress("DEPRECATION")
        val intent = KeyChain.createInstallIntent()
        intent.putExtra(KeyChain.EXTRA_CERTIFICATE, cert.encoded)
        intent.putExtra(KeyChain.EXTRA_NAME, "NetTrace CA")
        return intent
    }

    private fun buildCaX500Name(): X500Name {
        return X500NameBuilder(BCStyle.INSTANCE)
            .addRDN(BCStyle.O, DERUTF8String("nettrace"))
            .addRDN(BCStyle.CN, DERUTF8String("nettrace"))
            .build()
    }

    fun ensureCa(context: Context): Pair<PrivateKey, X509Certificate> = synchronized(lock) {
        val existingKey = cachedCaKey
        val existingCert = cachedCaCert
        if (existingKey != null && existingCert != null) {
            return existingKey to existingCert
        }

        val dir = File(context.applicationContext.filesDir, "certs").apply { mkdirs() }
        val p12File = File(dir, CA_FILE_NAME)
        if (p12File.exists()) {
            try {
                val ks = KeyStore.getInstance("PKCS12")
                p12File.inputStream().use { ks.load(it, CA_PASSWORD) }
                val key = ks.getKey(CA_ALIAS, CA_PASSWORD) as? PrivateKey
                val cert = ks.getCertificate(CA_ALIAS) as? X509Certificate
                if (key != null && cert != null && cert.notAfter.after(Date())) {
                    cachedCaKey = key
                    cachedCaCert = cert
                    cachedCaX500Name = X500Name.getInstance(cert.subjectX500Principal.encoded)
                    return key to cert
                }
            } catch (_: Exception) {
            }
        }

        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048, random)
        val kp: KeyPair = kpg.generateKeyPair()

        val now = System.currentTimeMillis()
        val notBefore = Date(now - 24L * 3600_000L)
        val notAfter = Date(now + 3650L * 24L * 3600_000L)
        val serial = BigInteger(64, random).abs().max(BigInteger.ONE)

        val subject = buildCaX500Name()
        val builder = JcaX509v3CertificateBuilder(
            subject,
            serial,
            notBefore,
            notAfter,
            subject,
            kp.public
        )
        val extUtils = JcaX509ExtensionUtils()
        builder.addExtension(Extension.basicConstraints, true, BasicConstraints(true))
        builder.addExtension(
            Extension.keyUsage,
            true,
            KeyUsage(KeyUsage.keyCertSign or KeyUsage.cRLSign or KeyUsage.digitalSignature)
        )
        builder.addExtension(
            Extension.subjectKeyIdentifier,
            false,
            extUtils.createSubjectKeyIdentifier(kp.public)
        )

        val signer = JcaContentSignerBuilder("SHA256withRSA").build(kp.private)
        val certHolder = builder.build(signer)
        val cert = JcaX509CertificateConverter()
            .setProvider(bcProvider)
            .getCertificate(certHolder)

        val ks = KeyStore.getInstance("PKCS12")
        ks.load(null, null)
        ks.setKeyEntry(CA_ALIAS, kp.private, CA_PASSWORD, arrayOf(cert))
        FileOutputStream(p12File).use { ks.store(it, CA_PASSWORD) }

        cachedCaKey = kp.private
        cachedCaCert = cert
        cachedCaX500Name = subject
        return kp.private to cert
    }

    fun getCaHashFileName(context: Context): String {
        ensureCa(context)
        val x500 = cachedCaX500Name ?: buildCaX500Name()
        val encoded = x500.encoded
        // Strip outer ASN.1 SEQUENCE header so SHA-1 matches OpenSSL X509_NAME_hash canonical form
        val innerStart = if (encoded.size >= 2 && (encoded[0].toInt() and 0xFF) == 0x30) {
            val lenByte = encoded[1].toInt() and 0xFF
            if ((lenByte and 0x80) == 0) 2 else 2 + (lenByte and 0x7F)
        } else 0
        val digest = MessageDigest.getInstance("SHA-1")
        digest.update(encoded, innerStart, encoded.size - innerStart)
        val md = digest.digest()
        val hashVal = ((md[0].toLong() and 0xFFL) or
            ((md[1].toLong() and 0xFFL) shl 8) or
            ((md[2].toLong() and 0xFFL) shl 16) or
            ((md[3].toLong() and 0xFFL) shl 24)) and 0xFFFFFFFFL
        return "%08x.0".format(Locale.US, hashVal)
    }

    fun getCaPemText(context: Context): String {
        val (_, cert) = ensureCa(context)
        val b64 = Base64.encodeToString(cert.encoded, Base64.NO_WRAP)
            .chunked(64)
            .joinToString("\n")
        return "-----BEGIN CERTIFICATE-----\n$b64\n-----END CERTIFICATE-----\n"
    }

    fun getOrCreateHostSslContext(context: Context, sniHost: String?, dstIp: String): SSLContext {
        val hostKey = sniHost?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() } ?: dstIp
        synchronized(hostSslCache) {
            hostSslCache[hostKey]?.let { return it }
        }

        val (caKey, caCert) = ensureCa(context)
        val caIssuer = cachedCaX500Name ?: X500Name.getInstance(caCert.subjectX500Principal.encoded)

        val leafKp = ensureLeafKeyPair()

        val now = System.currentTimeMillis()
        val notBefore = Date(now - 24L * 3600_000L)
        val notAfter = Date(now + 365L * 24L * 3600_000L)
        val serial = BigInteger(64, random).abs().max(BigInteger.ONE)

        val leafSubject = X500NameBuilder(BCStyle.INSTANCE)
            .addRDN(BCStyle.O, DERUTF8String("nettrace"))
            .addRDN(BCStyle.CN, DERUTF8String(hostKey.take(64)))
            .build()

        val builder = JcaX509v3CertificateBuilder(
            caIssuer,
            serial,
            notBefore,
            notAfter,
            leafSubject,
            leafKp.public
        )
        val extUtils = JcaX509ExtensionUtils()
        builder.addExtension(Extension.basicConstraints, false, BasicConstraints(false))
        builder.addExtension(
            Extension.keyUsage,
            true,
            KeyUsage(KeyUsage.digitalSignature or KeyUsage.keyEncipherment)
        )
        builder.addExtension(
            Extension.extendedKeyUsage,
            false,
            ExtendedKeyUsage(KeyPurposeId.id_kp_serverAuth)
        )
        builder.addExtension(
            Extension.authorityKeyIdentifier,
            false,
            extUtils.createAuthorityKeyIdentifier(caCert)
        )
        builder.addExtension(
            Extension.subjectKeyIdentifier,
            false,
            extUtils.createSubjectKeyIdentifier(leafKp.public)
        )

        val sanList = mutableListOf<GeneralName>()
        val isIpHost = isIpv4Literal(hostKey)
        if (!isIpHost && !sniHost.isNullOrBlank()) {
            sanList.add(GeneralName(GeneralName.dNSName, sniHost.trim()))
        }
        if (isIpv4Literal(dstIp)) {
            try {
                sanList.add(GeneralName(GeneralName.iPAddress, InetAddress.getByName(dstIp).hostAddress))
            } catch (_: Exception) {
                sanList.add(GeneralName(GeneralName.dNSName, dstIp))
            }
        }
        if (sanList.isEmpty()) {
            sanList.add(GeneralName(GeneralName.dNSName, hostKey))
        }
        builder.addExtension(
            Extension.subjectAlternativeName,
            false,
            GeneralNames(sanList.toTypedArray())
        )

        val signer = JcaContentSignerBuilder("SHA256withRSA").build(caKey)
        val leafCert = JcaX509CertificateConverter()
            .setProvider(bcProvider)
            .getCertificate(builder.build(signer))

        val leafKs = KeyStore.getInstance("PKCS12")
        leafKs.load(null, null)
        leafKs.setKeyEntry("host", leafKp.private, CA_PASSWORD, arrayOf(leafCert, caCert))

        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        kmf.init(leafKs, CA_PASSWORD)

        val sslCtx = SSLContext.getInstance("TLS")
        sslCtx.init(kmf.keyManagers, null, random)

        synchronized(hostSslCache) {
            hostSslCache[hostKey] = sslCtx
        }
        return sslCtx
    }

    private fun isIpv4Literal(value: String): Boolean {
        val parts = value.split('.')
        if (parts.size != 4) return false
        return parts.all { p ->
            val n = p.toIntOrNull()
            n != null && n in 0..255
        }
    }

    private data class ShellOut(val exitCode: Int, val stdout: String, val stderr: String)

    private fun runSuCommand(script: String, timeoutSec: Long = 15L, preferMountMaster: Boolean = true): ShellOut {
        val candidates = if (preferMountMaster) {
            listOf(listOf("su", "--mount-master"), listOf("su", "-mm"), listOf("su"))
        } else {
            listOf(listOf("su"))
        }
        var lastOut = ShellOut(-1, "", "su not available")
        for (cmd in candidates) {
            try {
                val pb = ProcessBuilder(cmd)
                val proc = pb.start()
                proc.outputStream.bufferedWriter().use { w ->
                    w.write(script)
                    w.newLine()
                    w.write("exit\n")
                    w.flush()
                }
                val finished = proc.waitFor(timeoutSec, TimeUnit.SECONDS)
                if (!finished) {
                    proc.destroyForcibly()
                    lastOut = ShellOut(-1, "", "Root command timed out")
                    continue
                }
                val out = proc.inputStream.bufferedReader().use { it.readText() }.trim()
                val err = proc.errorStream.bufferedReader().use { it.readText() }.trim()
                val code = proc.exitValue()
                lastOut = ShellOut(code, out, err)
                val errLower = err.lowercase(Locale.US)
                val unsupportedFlag = cmd.size > 1 && code != 0 && (
                    out.isBlank() ||
                        "option" in errLower ||
                        "usage" in errLower ||
                        "invalid" in errLower ||
                        "unrecognized" in errLower ||
                        "unknown" in errLower
                    )
                if (!unsupportedFlag) {
                    return lastOut
                }
            } catch (e: Exception) {
                lastOut = ShellOut(-1, "", e.message ?: "su not available")
            }
        }
        return lastOut
    }

    fun inspectRootStatus(context: Context): RootStatus {
        val hashName = getCaHashFileName(context)
        val res = runSuCommand(
            """
            UID_STR=${'$'}(id -u 2>/dev/null || echo "")
            SU_VER=${'$'}(su -v 2>/dev/null || magisk -v 2>/dev/null || echo "su")
            SYS_CA=0
            APEX_CA=0
            MOD_CA=0
            [ -f "/system/etc/security/cacerts/$hashName" ] && SYS_CA=1
            [ -f "/apex/com.android.conscrypt/cacerts/$hashName" ] && APEX_CA=1
            [ -f "/data/adb/modules/nettrace_ca/system/etc/security/cacerts/$hashName" ] && MOD_CA=1
            echo "UID=${'$'}UID_STR|VER=${'$'}SU_VER|SYS=${'$'}SYS_CA|APEX=${'$'}APEX_CA|MOD=${'$'}MOD_CA"
            """.trimIndent(),
            timeoutSec = 8L
        )
        val userInstalled = isUserCaInstalled(context)
        if (res.exitCode != 0 || !res.stdout.contains("UID=0")) {
            lastDetectedHasRoot = false
            suMountedCaVerified = false
            return RootStatus(
                hasRoot = false,
                suDetail = res.stderr.ifBlank { "No root shell (su denied or unrooted device)" },
                systemCaInstalled = false,
                apexCaInstalled = false,
                magiskModuleInstalled = false,
                userCaInstalled = userInstalled,
                caHashFile = hashName
            )
        }
        val map = HashMap<String, String>()
        for (part in res.stdout.lines().lastOrNull().orEmpty().split('|')) {
            val eq = part.indexOf('=')
            if (eq > 0) map[part.substring(0, eq)] = part.substring(eq + 1)
        }
        val sysInstalled = map["SYS"] == "1"
        val apexInstalled = map["APEX"] == "1"
        lastDetectedHasRoot = true
        suMountedCaVerified = sysInstalled || apexInstalled
        return RootStatus(
            hasRoot = true,
            suDetail = map["VER"].orEmpty().ifBlank { "Root UID 0" },
            systemCaInstalled = sysInstalled,
            apexCaInstalled = apexInstalled,
            magiskModuleInstalled = map["MOD"] == "1",
            userCaInstalled = userInstalled,
            caHashFile = hashName
        )
    }

    fun installCaToSystemStore(context: Context): RootActionResult {
        val hashName = getCaHashFileName(context)
        val pemText = getCaPemText(context)
        val stageDir = File(context.applicationContext.filesDir, "certs").apply { mkdirs() }
        val stageFile = File(stageDir, hashName)
        stageFile.writeText(pemText)

        val script = """
            set +e
            SRC="${stageFile.absolutePath}"
            CA_NAME="$hashName"
            TMP_SYS="/dev/nettrace_cacerts"
            TMP_APEX="/dev/nettrace_apex_cacerts"
            MOUNT_BIN=${'$'}(command -v mount 2>/dev/null || ls /system/bin/mount /bin/mount 2>/dev/null | head -n1)
            NSENTER_BIN=${'$'}(command -v nsenter 2>/dev/null || ls /system/bin/nsenter /vendor/bin/nsenter /sbin/nsenter 2>/dev/null | head -n1)

            if [ ! -f "${'$'}SRC" ]; then
              echo "ERR:CA_SOURCE_MISSING"
              exit 2
            fi

            # 1. Persistent Magisk / KernelSU / APatch module if /data/adb/modules exists
            MOD_OK=0
            if [ -d "/data/adb/modules" ]; then
              MOD_DIR="/data/adb/modules/nettrace_ca"
              mkdir -p "${'$'}MOD_DIR/system/etc/security/cacerts"
              cp "${'$'}SRC" "${'$'}MOD_DIR/system/etc/security/cacerts/${'$'}CA_NAME"
              chmod 0644 "${'$'}MOD_DIR/system/etc/security/cacerts/${'$'}CA_NAME"
              cat > "${'$'}MOD_DIR/module.prop" << 'EOF'
id=nettrace_ca
name=NetTrace Root CA
version=v1.0
versionCode=1
author=NetTrace
description=Installs NetTrace Root CA into system & Android 14+ Conscrypt stores
EOF
              cat > "${'$'}MOD_DIR/post-fs-data.sh" << 'EOF'
#!/system/bin/sh
MODDIR=${'$'}{0%/*}
if [ -d "/apex/com.android.conscrypt/cacerts" ]; then
  mkdir -p /dev/nettrace_boot_apex
  mount -t tmpfs tmpfs /dev/nettrace_boot_apex 2>/dev/null
  cp -f /apex/com.android.conscrypt/cacerts/* /dev/nettrace_boot_apex/ 2>/dev/null
  cp -f "${'$'}MODDIR/system/etc/security/cacerts/"* /dev/nettrace_boot_apex/ 2>/dev/null
  CNT=${'$'}(ls -1 /dev/nettrace_boot_apex 2>/dev/null | wc -l)
  if [ "${'$'}CNT" -ge 5 ]; then
    chown root:root /dev/nettrace_boot_apex/* 2>/dev/null
    chmod 0644 /dev/nettrace_boot_apex/* 2>/dev/null
    chcon u:object_r:system_security_cacerts_file:s0 /dev/nettrace_boot_apex/* 2>/dev/null
    mount --bind /dev/nettrace_boot_apex /apex/com.android.conscrypt/cacerts 2>/dev/null
  else
    umount /dev/nettrace_boot_apex 2>/dev/null
  fi
fi
EOF
              chmod 0755 "${'$'}MOD_DIR/post-fs-data.sh"
              MOD_OK=1
            fi

            # 2. Heal any empty/stale mount before copying, then safely tmpfs bind-mount /system/etc/security/cacerts
            for _TRY in 1 2 3; do
              CUR_SYS_CNT=${'$'}(ls -1 /system/etc/security/cacerts 2>/dev/null | wc -l)
              [ "${'$'}CUR_SYS_CNT" -ge 5 ] && break
              umount -l /system/etc/security/cacerts 2>/dev/null || umount /system/etc/security/cacerts 2>/dev/null || true
            done

            SYS_OK=0
            SYS_ORIG_CNT=${'$'}(ls -1 /system/etc/security/cacerts 2>/dev/null | wc -l)
            if [ "${'$'}SYS_ORIG_CNT" -ge 5 ]; then
              mkdir -p "${'$'}TMP_SYS"
              umount -l "${'$'}TMP_SYS" 2>/dev/null || umount "${'$'}TMP_SYS" 2>/dev/null || true
              mount -t tmpfs tmpfs "${'$'}TMP_SYS"
              cp -f /system/etc/security/cacerts/* "${'$'}TMP_SYS/" 2>/dev/null || true
              cp -f "${'$'}SRC" "${'$'}TMP_SYS/${'$'}CA_NAME"
              TMP_SYS_CNT=${'$'}(ls -1 "${'$'}TMP_SYS" 2>/dev/null | wc -l)
              if [ "${'$'}TMP_SYS_CNT" -ge 5 ] && [ -f "${'$'}TMP_SYS/${'$'}CA_NAME" ]; then
                chown root:root "${'$'}TMP_SYS/"* 2>/dev/null || true
                chmod 0644 "${'$'}TMP_SYS/"* 2>/dev/null || true
                chcon u:object_r:system_security_cacerts_file:s0 "${'$'}TMP_SYS/"* 2>/dev/null || chcon --reference=/system/etc/security/cacerts "${'$'}TMP_SYS/"* 2>/dev/null || true
                mount --bind "${'$'}TMP_SYS" /system/etc/security/cacerts
                if [ -n "${'$'}NSENTER_BIN" ] && [ -n "${'$'}MOUNT_BIN" ]; then
                  SYS_PIDS="1 ${android.os.Process.myPid()} ${'$'}(pidof zygote zygote64 webview_zygote usap32 usap64 system_server com.dts.freefireth com.dts.freefiremax com.nettrace.vpncapture 2>/dev/null)"
                  for ZPID in ${'$'}SYS_PIDS; do
                    [ -e "/proc/${'$'}ZPID/ns/mnt" ] && "${'$'}NSENTER_BIN" --mount=/proc/${'$'}ZPID/ns/mnt -- "${'$'}MOUNT_BIN" --bind "${'$'}TMP_SYS" /system/etc/security/cacerts 2>/dev/null || true
                  done
                fi
              else
                umount "${'$'}TMP_SYS" 2>/dev/null || true
              fi
              [ -f "/system/etc/security/cacerts/${'$'}CA_NAME" ] && SYS_OK=1
            fi

            # 3. Android 14+ Conscrypt APEX store + init/zygote/usap/app namespace propagation
            APEX_OK=0
            if [ -d "/apex/com.android.conscrypt/cacerts" ]; then
              for _TRY in 1 2 3; do
                CUR_APEX_CNT=${'$'}(ls -1 /apex/com.android.conscrypt/cacerts 2>/dev/null | wc -l)
                [ "${'$'}CUR_APEX_CNT" -ge 5 ] && break
                umount -l /apex/com.android.conscrypt/cacerts 2>/dev/null || umount /apex/com.android.conscrypt/cacerts 2>/dev/null || true
              done
              APEX_ORIG_CNT=${'$'}(ls -1 /apex/com.android.conscrypt/cacerts 2>/dev/null | wc -l)
              if [ "${'$'}APEX_ORIG_CNT" -ge 5 ]; then
                mkdir -p "${'$'}TMP_APEX"
                umount -l "${'$'}TMP_APEX" 2>/dev/null || umount "${'$'}TMP_APEX" 2>/dev/null || true
                mount -t tmpfs tmpfs "${'$'}TMP_APEX"
                cp -f /apex/com.android.conscrypt/cacerts/* "${'$'}TMP_APEX/" 2>/dev/null || true
                cp -f "${'$'}SRC" "${'$'}TMP_APEX/${'$'}CA_NAME"
                TMP_APEX_CNT=${'$'}(ls -1 "${'$'}TMP_APEX" 2>/dev/null | wc -l)
                if [ "${'$'}TMP_APEX_CNT" -ge 5 ] && [ -f "${'$'}TMP_APEX/${'$'}CA_NAME" ]; then
                  chown root:root "${'$'}TMP_APEX/"* 2>/dev/null || true
                  chmod 0644 "${'$'}TMP_APEX/"* 2>/dev/null || true
                  chcon u:object_r:system_security_cacerts_file:s0 "${'$'}TMP_APEX/"* 2>/dev/null || chcon --reference=/apex/com.android.conscrypt/cacerts "${'$'}TMP_APEX/"* 2>/dev/null || true
                  mount --bind "${'$'}TMP_APEX" /apex/com.android.conscrypt/cacerts
                  if [ -n "${'$'}NSENTER_BIN" ] && [ -n "${'$'}MOUNT_BIN" ]; then
                    APEX_PIDS="1 ${android.os.Process.myPid()} ${'$'}(pidof zygote zygote64 webview_zygote usap32 usap64 system_server com.dts.freefireth com.dts.freefiremax com.nettrace.vpncapture 2>/dev/null)"
                    for ZPID in ${'$'}APEX_PIDS; do
                      [ -e "/proc/${'$'}ZPID/ns/mnt" ] && "${'$'}NSENTER_BIN" --mount=/proc/${'$'}ZPID/ns/mnt -- "${'$'}MOUNT_BIN" --bind "${'$'}TMP_APEX" /apex/com.android.conscrypt/cacerts 2>/dev/null || true
                    done
                  fi
                else
                  umount "${'$'}TMP_APEX" 2>/dev/null || true
                fi
                [ -f "/apex/com.android.conscrypt/cacerts/${'$'}CA_NAME" ] && APEX_OK=1
              fi
            fi

            echo "SYS=${'$'}SYS_OK|APEX=${'$'}APEX_OK|MOD=${'$'}MOD_OK"
        """.trimIndent()

        val res = runSuCommand(script, timeoutSec = 15L)
        if (res.exitCode != 0 && !res.stdout.contains("SYS=1") && !res.stdout.contains("APEX=1")) {
            return RootActionResult(
                false,
                "Root System CA install failed: ${res.stderr.ifBlank { res.stdout.ifBlank { "su denied" } }}"
            )
        }
        lastDetectedHasRoot = true
        val sysOk = res.stdout.contains("SYS=1")
        val apexOk = res.stdout.contains("APEX=1")
        val modOk = res.stdout.contains("MOD=1")
        return if (sysOk || apexOk) {
            suMountedCaVerified = true
            val parts = mutableListOf<String>()
            if (sysOk) parts.add("/system/cacerts mounted")
            if (apexOk) parts.add("Android 14+ Conscrypt APEX mounted")
            if (modOk) parts.add("Magisk/KSU reboot module saved")
            RootActionResult(true, "Root CA ($hashName) installed: ${parts.joinToString(" · ")}. Force-stop & reopen Free Fire once!")
        } else {
            RootActionResult(false, "Could not mount Root CA into system store (${res.stderr.ifBlank { res.stdout }})")
        }
    }

    fun removeCaFromSystemStore(context: Context): RootActionResult {
        val hashName = getCaHashFileName(context)
        val res = runSuCommand(
            """
            set +e
            UMOUNT_BIN=${'$'}(command -v umount 2>/dev/null || ls /system/bin/umount /bin/umount 2>/dev/null | head -n1)
            NSENTER_BIN=${'$'}(command -v nsenter 2>/dev/null || ls /system/bin/nsenter /vendor/bin/nsenter /sbin/nsenter 2>/dev/null | head -n1)
            ALL_PIDS="1 ${android.os.Process.myPid()} ${'$'}(pidof zygote zygote64 webview_zygote usap32 usap64 system_server com.dts.freefireth com.dts.freefiremax com.nettrace.vpncapture 2>/dev/null)"
            rm -rf /data/adb/modules/nettrace_ca 2>/dev/null || true
            umount -l /system/etc/security/cacerts 2>/dev/null || umount /system/etc/security/cacerts 2>/dev/null || true
            if [ -n "${'$'}NSENTER_BIN" ] && [ -n "${'$'}UMOUNT_BIN" ]; then
              for ZPID in ${'$'}ALL_PIDS; do
                [ -e "/proc/${'$'}ZPID/ns/mnt" ] && "${'$'}NSENTER_BIN" --mount=/proc/${'$'}ZPID/ns/mnt -- "${'$'}UMOUNT_BIN" -l /system/etc/security/cacerts 2>/dev/null || true
              done
            fi
            umount -l /dev/nettrace_cacerts 2>/dev/null || umount /dev/nettrace_cacerts 2>/dev/null || true
            rm -rf /dev/nettrace_cacerts 2>/dev/null || true
            if [ -d "/apex/com.android.conscrypt/cacerts" ]; then
              umount -l /apex/com.android.conscrypt/cacerts 2>/dev/null || umount /apex/com.android.conscrypt/cacerts 2>/dev/null || true
              if [ -n "${'$'}NSENTER_BIN" ] && [ -n "${'$'}UMOUNT_BIN" ]; then
                for ZPID in ${'$'}ALL_PIDS; do
                  [ -e "/proc/${'$'}ZPID/ns/mnt" ] && "${'$'}NSENTER_BIN" --mount=/proc/${'$'}ZPID/ns/mnt -- "${'$'}UMOUNT_BIN" -l /apex/com.android.conscrypt/cacerts 2>/dev/null || true
                done
              fi
              umount -l /dev/nettrace_apex_cacerts 2>/dev/null || umount /dev/nettrace_apex_cacerts 2>/dev/null || true
              rm -rf /dev/nettrace_apex_cacerts 2>/dev/null || true
            fi
            REM=1
            [ -f "/system/etc/security/cacerts/$hashName" ] && REM=0
            [ -f "/apex/com.android.conscrypt/cacerts/$hashName" ] && REM=0
            echo "REMOVED=${'$'}REM"
            """.trimIndent(),
            timeoutSec = 12L
        )
        return if (res.exitCode == 0 || res.stdout.contains("REMOVED=1")) {
            suMountedCaVerified = false
            RootActionResult(true, "Removed NetTrace Root CA & Magisk module cleanly.")
        } else {
            RootActionResult(false, "Remove failed: ${res.stderr.ifBlank { "su required" }}")
        }
    }

    fun grantAppPermissionsViaRoot(context: Context): RootActionResult {
        val pkg = context.applicationContext.packageName
        val script = """
            set +e
            cmd appops set $pkg GET_USAGE_STATS allow 2>/dev/null || appops set $pkg GET_USAGE_STATS allow 2>/dev/null || true
            cmd appops set $pkg SYSTEM_ALERT_WINDOW allow 2>/dev/null || appops set $pkg SYSTEM_ALERT_WINDOW allow 2>/dev/null || true
            dumpsys deviceidle whitelist +$pkg 2>/dev/null || true
            pm grant $pkg android.permission.POST_NOTIFICATIONS 2>/dev/null || true
            echo "PERMS_OK"
        """.trimIndent()
        val res = runSuCommand(script, timeoutSec = 10L, preferMountMaster = false)
        val ok = res.exitCode == 0 && res.stdout.contains("PERMS_OK")
        if (ok) {
            lastDetectedHasRoot = true
        }
        return if (ok) {
            RootActionResult(true, "Root granted Usage Access, HUD Overlay & Battery No-Kill.")
        } else {
            RootActionResult(false, res.stderr.ifBlank { "su permission grant failed" })
        }
    }

    fun forceStopGameViaRoot(): Boolean {
        val res = runSuCommand(
            """
            am force-stop com.dts.freefireth 2>/dev/null || true
            am force-stop com.dts.freefiremax 2>/dev/null || true
            echo "STOP_OK"
            """.trimIndent(),
            timeoutSec = 6L,
            preferMountMaster = false
        )
        return res.exitCode == 0 && res.stdout.contains("STOP_OK")
    }

    fun ensureRootReady(context: Context, restartGameIfMounted: Boolean = false): RootActionResult {
        val status = inspectRootStatus(context)
        if (!status.hasRoot) {
            return RootActionResult(false, status.suDetail)
        }
        grantAppPermissionsViaRoot(context)
        setRootHttpsEnabled(context, true)
        if (!status.systemCaInstalled && !status.apexCaInstalled) {
            val installRes = installCaToSystemStore(context)
            if (!installRes.success) {
                return installRes
            }
            if (restartGameIfMounted) {
                forceStopGameViaRoot()
            }
            return RootActionResult(
                true,
                "Root Auto-Setup complete (${status.caHashFile}) + permissions granted${if (restartGameIfMounted) " · Free Fire restarted" else ""}"
            )
        }
        if (restartGameIfMounted) {
            forceStopGameViaRoot()
        }
        return RootActionResult(
            true,
            "Root System CA (${status.caHashFile}) + Auto-Stop/HUD/No-Kill permissions active!"
        )
    }

    fun exportCaToDownloads(context: Context): String? {
        val pemBytes = getCaPemText(context).toByteArray(Charsets.UTF_8)
        val fileName = "NetTrace_RootCA.crt"
        val subFolder = "NetTraceVPN"

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            for (mime in listOf("application/x-x509-ca-cert", "application/octet-stream", "text/plain")) {
                try {
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                        put(MediaStore.Downloads.MIME_TYPE, mime)
                        put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$subFolder")
                        put(MediaStore.Downloads.IS_PENDING, 1)
                    }
                    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: continue
                    resolver.openOutputStream(uri)?.use { it.write(pemBytes) }
                    val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                    resolver.update(uri, done, null, null)
                    return "${Environment.DIRECTORY_DOWNLOADS}/$subFolder/$fileName"
                } catch (_: Exception) {
                }
            }
            null
        } else {
            try {
                @Suppress("DEPRECATION")
                val dlDir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    subFolder
                ).apply { mkdirs() }
                val dest = File(dlDir, fileName)
                dest.writeBytes(pemBytes)
                dest.absolutePath
            } catch (_: Exception) {
                null
            }
        }
    }
}
