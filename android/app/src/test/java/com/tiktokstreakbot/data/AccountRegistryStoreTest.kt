package com.tiktokstreakbot.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AccountRegistryStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun seedsInitialAccountWhenMultiEnabledAndPersistsMutations() {
        val file = File(tempFolder.root, "accounts_registry.json")
        val store = AccountRegistryStore(file, seedDefaultIfEmpty = true)

        val initial = store.getAccounts()
        assertEquals(1, initial.size)
        assertEquals("acc_1", initial[0].id)
        assertEquals("Account 1", initial[0].label)
        assertEquals("tsb_acc_1", initial[0].profileName)
        assertTrue(initial[0].enabled)

        val second = store.addAccount("Alt Shop")
        assertEquals("acc_2", second.id)
        assertEquals("Alt Shop", second.label)
        assertTrue(second.profileName.startsWith("tsb_"))
        assertNotEquals(initial[0].profileName, second.profileName)

        store.renameAccount("acc_1", "Main")
        store.updateAccountUsername("acc_1", "@GayKning")
        store.setAccountEnabled("acc_2", false)

        val reloaded = AccountRegistryStore(file, seedDefaultIfEmpty = false).getAccounts()
        assertEquals(2, reloaded.size)
        assertEquals("Main", reloaded[0].label)
        assertEquals("gaykning", reloaded[0].username)
        assertEquals("Main (@gaykning)", reloaded[0].displayWithHandle)
        assertFalse(reloaded[1].enabled)

        val removed = store.removeAccount("acc_2")
        assertNotNull(removed)
        assertEquals(1, AccountRegistryStore(file, seedDefaultIfEmpty = false).getAccounts().size)
        assertNull(store.removeAccount("non_existent"))
    }

    @Test
    fun rejectsDefaultProfileNameAndRecoversFromCorruptJsonViaBackup() {
        assertEquals("tsb_acc_1", AccountRegistryStore.sanitizeProfileName("Default", "acc_1"))
        assertEquals("tsb_acc_1", AccountRegistryStore.sanitizeProfileName("   ", "acc_1"))
        assertEquals("tsb_custom_slot", AccountRegistryStore.sanitizeProfileName("custom-slot!", "acc_9"))

        val file = File(tempFolder.root, "accounts_registry.json")
        val store = AccountRegistryStore(file, seedDefaultIfEmpty = true)
        store.addAccount("Second")

        // Corrupt primary file; .bak recovery must restore both accounts
        file.writeText("{corrupt", Charsets.UTF_8)
        val recovered = AccountRegistryStore(file, seedDefaultIfEmpty = false).getAccounts()
        assertEquals(2, recovered.size)
        assertEquals("Second", recovered[1].label)
    }
}
