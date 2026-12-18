package com.tiktokstreakbot.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

data class AccountSlot(
    val id: String,
    val label: String,
    val profileName: String,
    val enabled: Boolean = true,
    val username: String? = null
) {
    val displayLabel: String
        get() = label.trim().ifEmpty { id }

    val displayWithHandle: String
        get() {
            val h = ConfigStore.normalizeHandle(username)
            return if (h != null &&
                !displayLabel.equals("@$h", ignoreCase = true) &&
                !displayLabel.equals(h, ignoreCase = true)
            ) {
                "$displayLabel (@$h)"
            } else {
                displayLabel
            }
        }
}

class AccountRegistryStore(
    private val registryFile: File,
    private val seedDefaultIfEmpty: Boolean = true
) {
    private val lock = Any()
    private val _accountsFlow = MutableStateFlow<List<AccountSlot>>(emptyList())
    val accountsFlow: StateFlow<List<AccountSlot>> = _accountsFlow.asStateFlow()

    init {
        load()
    }

    fun getAccounts(): List<AccountSlot> = synchronized(lock) { _accountsFlow.value }

    fun getAccount(accountId: String): AccountSlot? = synchronized(lock) {
        _accountsFlow.value.firstOrNull { it.id == accountId }
    }

    fun load(): List<AccountSlot> {
        synchronized(lock) {
            val bakFile = File(registryFile.parentFile, "${registryFile.name}.bak")
            if (!registryFile.exists() && !bakFile.exists()) {
                val initial = if (seedDefaultIfEmpty) {
                    listOf(
                        AccountSlot(
                            id = "acc_1",
                            label = "Account 1",
                            profileName = "tsb_acc_1",
                            enabled = true
                        )
                    )
                } else {
                    emptyList()
                }
                _accountsFlow.value = initial
                saveUnlocked(initial)
                return initial
            }

            val parsed = runCatching {
                parseJson(JSONObject(registryFile.readText(Charsets.UTF_8)))
            }.recoverCatching {
                if (bakFile.exists()) {
                    parseJson(JSONObject(bakFile.readText(Charsets.UTF_8)))
                } else {
                    throw it
                }
            }.getOrElse {
                val fallback = if (seedDefaultIfEmpty) {
                    listOf(AccountSlot(id = "acc_1", label = "Account 1", profileName = "tsb_acc_1", enabled = true))
                } else {
                    emptyList()
                }
                saveUnlocked(fallback)
                fallback
            }

            _accountsFlow.value = parsed
            return parsed
        }
    }

    fun addAccount(label: String? = null): AccountSlot {
        synchronized(lock) {
            val current = _accountsFlow.value
            val existingIds = current.map { it.id }.toSet()
            var seq = current.size + 1
            while ("acc_$seq" in existingIds) {
                seq++
            }
            val suffix = UUID.randomUUID().toString().replace("-", "").take(6).lowercase()
            val id = if ("acc_$seq" !in existingIds && current.size < 99) "acc_$seq" else "acc_${seq}_$suffix"
            val profileName = sanitizeProfileName("tsb_$id", fallbackId = id)
            val cleanLabel = label?.trim()?.takeIf { it.isNotEmpty() } ?: "Account $seq"
            val created = AccountSlot(
                id = id,
                label = cleanLabel.take(40),
                profileName = profileName,
                enabled = true,
                username = null
            )
            val updated = current + created
            commitUnlocked(updated)
            return created
        }
    }

    fun renameAccount(accountId: String, newLabel: String) {
        synchronized(lock) {
            val clean = newLabel.trim().take(40)
            if (clean.isEmpty()) return
            val current = _accountsFlow.value
            var changed = false
            val updated = current.map { slot ->
                if (slot.id == accountId && slot.label != clean) {
                    changed = true
                    slot.copy(label = clean)
                } else {
                    slot
                }
            }
            if (changed) commitUnlocked(updated)
        }
    }

    fun setAccountEnabled(accountId: String, enabled: Boolean) {
        synchronized(lock) {
            val current = _accountsFlow.value
            var changed = false
            val updated = current.map { slot ->
                if (slot.id == accountId && slot.enabled != enabled) {
                    changed = true
                    slot.copy(enabled = enabled)
                } else {
                    slot
                }
            }
            if (changed) commitUnlocked(updated)
        }
    }

    fun updateAccountUsername(accountId: String, username: String?) {
        synchronized(lock) {
            val norm = ConfigStore.normalizeHandle(username) ?: return
            val current = _accountsFlow.value
            var changed = false
            val updated = current.map { slot ->
                if (slot.id == accountId && slot.username != norm) {
                    changed = true
                    slot.copy(username = norm)
                } else {
                    slot
                }
            }
            if (changed) commitUnlocked(updated)
        }
    }

    fun removeAccount(accountId: String): AccountSlot? {
        synchronized(lock) {
            val current = _accountsFlow.value
            val target = current.firstOrNull { it.id == accountId } ?: return null
            val updated = current.filterNot { it.id == accountId }
            commitUnlocked(updated)
            return target
        }
    }

    private fun commitUnlocked(updated: List<AccountSlot>) {
        _accountsFlow.value = updated
        saveUnlocked(updated)
    }

    private fun saveUnlocked(accounts: List<AccountSlot>) {
        runCatching {
            registryFile.parentFile?.mkdirs()
            val payload = toJson(accounts).toString(2).toByteArray(Charsets.UTF_8)
            val tmpFile = File(registryFile.parentFile, "${registryFile.name}.tmp")
            FileOutputStream(tmpFile).use { fos ->
                fos.write(payload)
                fos.fd.sync()
            }
            val bakFile = File(registryFile.parentFile, "${registryFile.name}.bak")
            if (registryFile.exists() && !bakFile.exists()) {
                runCatching { registryFile.copyTo(bakFile, overwrite = true) }
            }
            if (!tmpFile.renameTo(registryFile)) {
                FileOutputStream(registryFile).use { fos ->
                    fos.write(payload)
                    fos.fd.sync()
                }
                tmpFile.delete()
            }
            val bakTmpFile = File(registryFile.parentFile, "${registryFile.name}.bak.tmp")
            FileOutputStream(bakTmpFile).use { fos ->
                fos.write(payload)
                fos.fd.sync()
            }
            if (!bakTmpFile.renameTo(bakFile)) {
                FileOutputStream(bakFile).use { fos ->
                    fos.write(payload)
                    fos.fd.sync()
                }
                bakTmpFile.delete()
            }
        }
    }

    private fun parseJson(root: JSONObject): List<AccountSlot> {
        val arr = root.optJSONArray("accounts") ?: return emptyList()
        val seenIds = HashSet<String>()
        val seenProfiles = HashSet<String>()
        val out = ArrayList<AccountSlot>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val rawId = obj.optString("id", "").trim()
            val safeId = sanitizeId(rawId) ?: continue
            if (!seenIds.add(safeId)) continue

            val rawLabel = if (obj.isNull("label")) "" else obj.optString("label", "").trim()
            val label = rawLabel.ifEmpty { "Account ${out.size + 1}" }.take(40)
            val rawProfile = if (obj.isNull("profile_name")) "" else obj.optString("profile_name", "").trim()
            var profile = sanitizeProfileName(rawProfile, fallbackId = safeId)
            if (!seenProfiles.add(profile)) {
                profile = sanitizeProfileName("tsb_${safeId}_${out.size + 1}", fallbackId = safeId)
                seenProfiles.add(profile)
            }
            val enabled = obj.optBoolean("enabled", true)
            val rawUsername = if (obj.isNull("username")) null else obj.optString("username", "").ifBlank { null }
            out.add(
                AccountSlot(
                    id = safeId,
                    label = label,
                    profileName = profile,
                    enabled = enabled,
                    username = ConfigStore.normalizeHandle(rawUsername)
                )
            )
        }
        return out
    }

    private fun toJson(accounts: List<AccountSlot>): JSONObject {
        val arr = JSONArray()
        for (slot in accounts) {
            arr.put(
                JSONObject().apply {
                    put("id", slot.id)
                    put("label", slot.label)
                    put("profile_name", slot.profileName)
                    put("enabled", slot.enabled)
                    put("username", ConfigStore.normalizeHandle(slot.username) ?: JSONObject.NULL)
                }
            )
        }
        return JSONObject().apply {
            put("version", "1.0.0")
            put("accounts", arr)
        }
    }

    companion object {
        private val SAFE_ID_REGEX = Regex("^[a-z0-9_]{2,40}$")

        fun sanitizeId(raw: String?): String? {
            val cleaned = raw?.trim()?.lowercase()?.replace(Regex("[^a-z0-9_]+"), "_")?.trim('_')
                ?: return null
            return cleaned.take(40).takeIf { SAFE_ID_REGEX.matches(it) }
        }

        fun sanitizeProfileName(raw: String?, fallbackId: String): String {
            val cleaned = raw?.trim()?.replace(Regex("[^A-Za-z0-9_]+"), "_")?.trim('_').orEmpty()
            if (cleaned.isEmpty() || cleaned.equals("Default", ignoreCase = true)) {
                return "tsb_${fallbackId.replace(Regex("[^A-Za-z0-9_]+"), "_")}"
            }
            return if (cleaned.startsWith("tsb_")) cleaned.take(48) else "tsb_${cleaned.take(44)}"
        }
    }
}
