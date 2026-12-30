package kr.sumi.checkin

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec

/** 쿠키 암호화 저장. 테스트 환경에는 Android Keystore가 없어 같은 AES-GCM을 JVM 키로 흉내 낸다. */
class CookieVaultTest {
    private val original = CookieVault.cipher
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private var broken = false

    private val jvmCodec = object : CookieVault.Codec {
        override fun encrypt(plain: ByteArray): ByteArray {
            check(!broken)
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
            return c.iv + c.doFinal(plain)
        }
        override fun decrypt(sealed: ByteArray): ByteArray {
            check(!broken)
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, sealed, 0, 12)) }
            return c.doFinal(sealed, 12, sealed.size - 12)
        }
    }

    private val cookie = "ltoken_v2=v2_abc; ltuid_v2=100000000; account_mid_v2=xyz"
    private val context = MemoryPrefsContext(android.content.ContextWrapper(null))
    private fun raw() = context.getSharedPreferences("hoyo_acc_100000000", 0).getString("cookie", null)

    @Before fun useJvmCodec() { CookieVault.cipher = jvmCodec }
    @After fun restore() { CookieVault.cipher = original }

    @Test fun savedCookieIsNotPlainText() {
        val store = Store(context, "100000000")
        store.cookie = cookie
        val stored = raw()!!
        assertTrue(stored.startsWith(CookieVault.PREFIX))
        assertFalse(stored.contains("ltoken_v2"))
        assertEquals(cookie, store.cookie)
    }

    @Test fun oldPlainCookieIsReadAndSealedInPlace() {
        context.getSharedPreferences("hoyo_acc_100000000", 0).edit().putString("cookie", cookie).commit()
        val store = Store(context, "100000000")
        assertEquals(cookie, store.cookie)
        assertTrue(raw()!!.startsWith(CookieVault.PREFIX))
        assertEquals(cookie, store.cookie)
    }

    @Test fun keystoreFailureKeepsWorkingInPlainText() {
        broken = true
        val store = Store(context, "100000000")
        store.cookie = cookie
        assertEquals(cookie, raw())
        assertEquals(cookie, store.cookie)
    }

    @Test fun unreadableCookieMeansLoggedOut() {
        val store = Store(context, "100000000")
        store.cookie = cookie
        broken = true
        assertNull(store.cookie)
    }

    @Test fun clearingRemovesIt() {
        val store = Store(context, "100000000")
        store.cookie = cookie
        store.cookie = null
        assertNull(raw())
        assertNull(store.cookie)
    }
}
