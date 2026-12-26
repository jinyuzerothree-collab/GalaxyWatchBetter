package com.watchbetter.companion.hook

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.Environment
import android.provider.Settings
import android.util.Base64
import de.robv.android.xposed.XposedBridge
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * 三星健康全量加密数据库（/data/data/com.sec.android.app.shealth/databases/）进程内解密与全指标提取引擎。
 *
 * 直接运行在 `com.sec.android.app.shealth` 同 UID 进程内（经 PhoneSHealthHooks 触发），无需临时 su 切换 UID：
 * 1. 标准 Keystore 路径：
 *    - 读取 16 位 ASCII hex `android_id` -> SHA-256 导出 GCM IV，校验与 `aks_verify_iv` 一致；
 *    - 调用 `PlatformKeystore.ensureInstalled()` 注册 AndroidKeyStore (keystore2)；
 *    - 用硬件密钥 `AKS_ALIAS` + `AES/GCM/NoPadding`（128 位 tag，AAD = "Y4FamilyForever!"）
 *      分别解密 `aks`（144B -> 128B 数据库密钥）与 `aks_verify`（304B -> 288B）；
 *    - 校验 `SHA-256(aks_verify[0..256]) == aks_verify[256..288]`。
 * 2. 旧版加密回退路径：
 *    - `android_id` 走 MD5 口令变体 + `PBKDF2WithHmacSHA1(SHealthSalt 128B, 1000 iter, 256-bit)`
 *      -> `AES/ECB/PKCS5Padding` 解密 `encryptedKeystore` / `TempEncryptedKeystore`（144B -> 128B）并核对 `km_key_md`。
 * 3. 反射调用 `com.samsung.android.database.sqlite.SQLiteDatabase.convertToPlainDatabase(File, File, byte[])`
 *    导出标准明文 SQLite（校验 "SQLite format 3\0" 头部），并可一次提取全部生理与隐私表汇总供大模型分析。
 */
object SamsungHealthDbDecryptor {

    private const val TAG = "WBCompanion/SHealthDecrypt"
    private const val AAD_STR = "Y4FamilyForever!"

    data class DecryptResult(
        val ok: Boolean,
        val method: String,
        val decryptedCount: Int,
        val totalDbCount: Int,
        val outputDir: String,
        val message: String,
        val fullMetricsJson: String = ""
    )

    fun decryptAndExportAll(ctx: Context, classLoader: ClassLoader): DecryptResult {
        return try {
            val appDataDir = File(ctx.applicationInfo.dataDir)
            val dbDir = File(appDataDir, "databases")
            val androidId = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ANDROID_ID)
                ?.trim().orEmpty()
            if (androidId.isBlank()) {
                return DecryptResult(false, "none", 0, 0, "", "无法读取 android_id")
            }

            val gcmIvFull = sha256(androidId.toByteArray(StandardCharsets.US_ASCII))
            val aksVerifyIv = readKeyFile(appDataDir, "aks_verify_iv")
            val isStandard = aksVerifyIv != null && aksVerifyIv.contentEquals(gcmIvFull)

            var dbKey: ByteArray? = null
            var usedMethod = ""

            // ---------- 路径 A：标准 AndroidKeyStore (AKS_ALIAS + AES/GCM/NoPadding + AAD) ----------
            if (isStandard) {
                try {
                    ensurePlatformKeystore(classLoader)
                    val aksCipher = readKeyFile(appDataDir, "aks")
                        ?: throw IllegalStateException("缺少 aks 密钥文件")
                    val aksVerifyCipher = readKeyFile(appDataDir, "aks_verify")
                        ?: throw IllegalStateException("缺少 aks_verify 校验文件")

                    val aksPlain = gcmDecrypt(aksCipher, gcmIvFull)
                    val verifyPlain = gcmDecrypt(aksVerifyCipher, gcmIvFull)
                    if (verifyPlain.size < 288) {
                        throw IllegalStateException("aks_verify 明文长度异常: ${verifyPlain.size}")
                    }
                    val head256 = verifyPlain.copyOfRange(0, 256)
                    val tail32 = verifyPlain.copyOfRange(verifyPlain.size - 32, verifyPlain.size)
                    if (!sha256(head256).contentEquals(tail32)) {
                        throw IllegalStateException("aks_verify 前256B SHA-256 校验未通过")
                    }
                    dbKey = aksPlain
                    usedMethod = "AndroidKeyStore(AKS_ALIAS/GCM)"
                } catch (t: Throwable) {
                    XposedBridge.log("$TAG standard keystore path failed, trying legacy: $t")
                    dbKey = null
                }
            }

            // ---------- 路径 B：旧版回退（android_id MD5 -> PBKDF2WithHmacSHA1 1000次 -> AES/ECB） ----------
            if (dbKey == null) {
                val salt = readKeyFile(appDataDir, "SHealthSalt")
                val encKs = readKeyFile(appDataDir, "encryptedKeystore")
                    ?: readKeyFile(appDataDir, "TempEncryptedKeystore")
                val kmMd = readKeyFile(appDataDir, "km_key_md")
                if (salt != null && encKs != null) {
                    for (pass in legacyPasswordVariants(androidId)) {
                        try {
                            val kf = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1")
                            val spec = PBEKeySpec(pass.toCharArray(), salt, 1000, 256)
                            val aesKey = kf.generateSecret(spec).encoded
                            val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
                            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(aesKey, "AES"))
                            val candidate = cipher.doFinal(encKs)
                            if (candidate.size == 128) {
                                // 若存在 km_key_md，优先接受 SHA-256 匹配的候选密钥
                                if (kmMd == null || sha256(candidate).contentEquals(kmMd)) {
                                    dbKey = candidate
                                    usedMethod = "Legacy(PBKDF2+AES/ECB)"
                                    break
                                }
                                if (dbKey == null) {
                                    dbKey = candidate
                                    usedMethod = "Legacy(PBKDF2+AES/ECB,unverified)"
                                }
                            }
                        } catch (_: Throwable) {
                        }
                    }
                }
            }

            if (dbKey == null) {
                return DecryptResult(
                    false, "failed", 0, 0, "",
                    "未解出 128B 数据库密钥（标准路径=$isStandard，请确认三星健康已初始化）"
                )
            }

            // ---------- 反射调用三星 SQLiteDatabase.convertToPlainDatabase ----------
            val secSqlite = Class.forName(
                "com.samsung.android.database.sqlite.SQLiteDatabase", true, classLoader
            )
            val convertMethod = secSqlite.getMethod(
                "convertToPlainDatabase", File::class.java, File::class.java, ByteArray::class.java
            )

            // 输出目录优先放到公共下载目录，便于用户直接压缩发给任意 AI 或由伴侣读取
            val outDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "WatchBetter_SHealth_Plain"
            ).let { pub ->
                if (pub.exists() || pub.mkdirs()) pub else File(ctx.cacheDir, "wb_shealth_plain").apply { mkdirs() }
            }

            val dbs = collectDbFiles(dbDir)
            var okCount = 0
            val plainFiles = mutableListOf<File>()
            for (db in dbs) {
                try {
                    val outFile = File(outDir, "${db.name}.plain.db")
                    if (outFile.exists()) outFile.delete()
                    convertMethod.invoke(null, db.absoluteFile, outFile.absoluteFile, dbKey)
                    if (isValidSqliteHeader(outFile)) {
                        okCount++
                        plainFiles += outFile
                    }
                } catch (t: Throwable) {
                    XposedBridge.log("$TAG convert ${db.name} failed: $t")
                }
            }

            // 从解密后的主表直接汇总全部生理与隐私指标 JSON，供伴侣大模型分析使用
            val summaryJson = extractComprehensiveMetricsFromPlainDbs(plainFiles)

            DecryptResult(
                ok = okCount > 0,
                method = usedMethod,
                decryptedCount = okCount,
                totalDbCount = dbs.size,
                outputDir = outDir.absolutePath,
                message = "已通过 $usedMethod 成功解密 $okCount/${dbs.size} 个明文库至 ${outDir.absolutePath}",
                fullMetricsJson = summaryJson
            )
        } catch (t: Throwable) {
            XposedBridge.log("$TAG decryptAndExportAll error: $t")
            DecryptResult(false, "error", 0, 0, "", "解密异常：${t.message ?: t}")
        }
    }

    /** 直接读取明文 SQLite 主表中的全量数据（含隐私画像 + 三星官方导出隐藏的高阶指标） */
    private fun extractComprehensiveMetricsFromPlainDbs(plainFiles: List<File>): String {
        val items = JSONArray()
        for (f in plainFiles) {
            var db: SQLiteDatabase? = null
            try {
                db = SQLiteDatabase.openDatabase(f.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
                val tables = mutableSetOf<String>()
                db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null).use { c ->
                    while (c.moveToNext()) tables += c.getString(0)
                }

                fun queryLatest(table: String, orderCol: String, extractor: (android.database.Cursor) -> Unit) {
                    if (table !in tables) return
                    runCatching {
                        db.rawQuery("SELECT * FROM \"$table\" ORDER BY \"$orderCol\" DESC LIMIT 1", null).use { c ->
                            if (c.moveToFirst()) extractor(c)
                        }
                    }
                }

                fun add(key: String, label: String, value: String, unit: String = "", source: String = "手机三星健康明文库") {
                    if (value.isBlank()) return
                    items.put(JSONObject().apply {
                        put("key", key)
                        put("label", label)
                        put("value", value)
                        put("unit", unit)
                        put("source", source)
                        put("time", System.currentTimeMillis())
                    })
                }

                // 个人隐私档案（身高/体重/年龄/性别）
                if ("user_profile" in tables) {
                    runCatching {
                        db.rawQuery("SELECT key, value FROM user_profile", null).use { c ->
                            val map = HashMap<String, String>()
                            while (c.moveToNext()) {
                                val k = c.getString(0) ?: continue
                                val v = c.getString(1) ?: continue
                                map[k] = v
                            }
                            map["height"]?.let { add("profile_height", "身高", it, "cm", "隐私档案") }
                            map["weight"]?.let { add("profile_weight", "档案体重", it, "kg", "隐私档案") }
                            map["gender"]?.let { add("profile_gender", "性别", it, "", "隐私档案") }
                            map["birth_date"]?.let { add("profile_birth", "出生日期", it, "", "隐私档案") }
                        }
                    }
                }

                // 血管负荷 / 抗氧化 / 夜间皮温 / AGEs / 能量分 / 血压 / 体成分 / 呼吸率 / 睡眠 / 心率 / 血氧 / 压力
                queryLatest("mean_arterial_pressure", "end_time") { c ->
                    val idx = c.getColumnIndex("measurement")
                    if (idx >= 0 && !c.isNull(idx)) add("phone_vascular", "血管负荷(手机库)", "%.1f".format(c.getFloat(idx)), "基线偏离")
                }
                queryLatest("antioxidant", "start_time") { c ->
                    val idx = c.getColumnIndex("antioxidant")
                    if (idx >= 0 && !c.isNull(idx)) add("phone_antioxidant", "抗氧化指数(手机库)", c.getInt(idx).toString(), "分")
                }
                queryLatest("skin_temperature", "start_time") { c ->
                    val idx = c.getColumnIndex("temperature")
                    if (idx >= 0 && !c.isNull(idx)) add("phone_skin_temp", "夜间皮温(手机库)", "%.1f".format(c.getFloat(idx)), "°C")
                }
                queryLatest("advanced_glycation_endproduct", "day_time") { c ->
                    val idx = c.getColumnIndex("score")
                    if (idx >= 0 && !c.isNull(idx)) add("phone_ages", "AGEs指数(手机库)", c.getInt(idx).toString(), "分")
                }
                queryLatest("blood_pressure", "start_time") { c ->
                    val s = c.getColumnIndex("systolic")
                    val d = c.getColumnIndex("diastolic")
                    if (s >= 0 && d >= 0 && !c.isNull(s) && !c.isNull(d)) {
                        add("phone_bp", "最近血压", "${c.getFloat(s).toInt()}/${c.getFloat(d).toInt()}", "mmHg", "SHM/三星健康库")
                    }
                }
                queryLatest("vitality_score", "day_time") { c ->
                    val idx = c.getColumnIndex("total_score")
                    if (idx >= 0 && !c.isNull(idx)) add("phone_energy", "能量分(手机库)", c.getInt(idx).toString(), "分")
                }
                queryLatest("weight", "start_time") { c ->
                    val w = c.getColumnIndex("weight")
                    val bf = c.getColumnIndex("body_fat")
                    val mm = c.getColumnIndex("muscle_mass")
                    if (w >= 0 && !c.isNull(w)) add("phone_weight", "体重", "%.1f".format(c.getFloat(w)), "kg")
                    if (bf >= 0 && !c.isNull(bf) && c.getFloat(bf) > 0f) add("phone_body_fat", "体脂率", "%.1f".format(c.getFloat(bf)), "%")
                    if (mm >= 0 && !c.isNull(mm) && c.getFloat(mm) > 0f) add("phone_muscle", "骨骼肌", "%.1f".format(c.getFloat(mm)), "kg")
                }
            } catch (_: Throwable) {
            } finally {
                runCatching { db?.close() }
            }
        }
        return JSONObject().put("items", items).toString()
    }

    private fun ensurePlatformKeystore(cl: ClassLoader) {
        val candidates = listOf(
            "com.samsung.android.security.fke.PlatformKeystore",
            "com.samsung.android.knox.keystore.PlatformKeystore",
            "com.samsung.android.security.PlatformKeystore"
        )
        for (name in candidates) {
            runCatching {
                val cls = Class.forName(name, false, cl)
                cls.declaredMethods.firstOrNull { it.name == "ensureInstalled" && it.parameterCount == 0 }?.let { m ->
                    m.isAccessible = true
                    m.invoke(null)
                    return
                }
            }
        }
    }

    private fun gcmDecrypt(cipherBlob: ByteArray, gcmIvFull: ByteArray): ByteArray {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val alias = listOf("AKS_ALIAS", "shealth_aks_alias").firstOrNull { ks.containsAlias(it) }
            ?: ks.aliases().toList().firstOrNull { it.contains("AKS", ignoreCase = true) }
            ?: throw IllegalStateException("AndroidKeyStore 中未找到 AKS_ALIAS")
        val key = ks.getKey(alias, null) as SecretKey

        val iv12 = gcmIvFull.copyOf(12)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv12))
        c.updateAAD(AAD_STR.toByteArray(StandardCharsets.US_ASCII))
        return c.doFinal(cipherBlob)
    }

    private fun legacyPasswordVariants(androidId: String): List<String> {
        val md5Hex = hex(MessageDigest.getInstance("MD5").digest(androidId.toByteArray(StandardCharsets.US_ASCII)))
        return listOf(md5Hex, md5Hex.uppercase(), androidId, androidId.lowercase(), androidId.uppercase())
    }

    private fun collectDbFiles(dbDir: File): List<File> {
        val out = mutableListOf<File>()
        fun walk(d: File, depth: Int) {
            if (depth > 2) return
            d.listFiles()?.forEach { f ->
                if (f.isDirectory) walk(f, depth + 1)
                else if ((f.name.endsWith(".db") || f.name.endsWith(".sqlite")) && !f.name.endsWith("-journal")) {
                    out += f
                }
            }
        }
        if (dbDir.exists()) walk(dbDir, 0)
        return out
    }

    private fun readKeyFile(root: File, name: String): ByteArray? {
        fun search(dir: File, depth: Int): File? {
            if (depth > 4) return null
            dir.listFiles()?.forEach { f ->
                if (f.isDirectory) {
                    search(f, depth + 1)?.let { return it }
                } else if (f.name == name) {
                    return f
                }
            }
            return null
        }
        val target = search(root, 0) ?: return null
        val raw = target.readBytes()
        return tryBase64Decode(raw) ?: raw
    }

    private fun tryBase64Decode(raw: ByteArray): ByteArray? {
        val s = String(raw, StandardCharsets.US_ASCII).trim()
        if (s.isEmpty()) return null
        if (s.any { it !in 'A'..'Z' && it !in 'a'..'z' && it !in '0'..'9' && it != '+' && it != '/' && it != '=' && it != '\n' && it != '\r' }) {
            return null
        }
        return runCatching { Base64.decode(s, Base64.DEFAULT) }.getOrNull()
    }

    private fun isValidSqliteHeader(f: File): Boolean {
        if (!f.exists() || f.length() < 16) return false
        val hdr = ByteArray(16)
        FileInputStream(f).use { it.read(hdr) }
        return String(hdr, StandardCharsets.US_ASCII) == "SQLite format 3\u0000"
    }

    private fun sha256(bytes: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun hex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(it) }
}
