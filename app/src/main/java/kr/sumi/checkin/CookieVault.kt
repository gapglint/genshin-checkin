package kr.sumi.checkin

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 로그인 쿠키를 Android Keystore의 키(AES-256-GCM)로 암호화해 저장한다.
 * 키는 기기의 Keystore 밖으로 나오지 않아, 앱 저장소 파일만 빼 가서는 쿠키를 읽을 수 없다.
 * 앱을 지우면 키와 저장소가 함께 지워진다(백업·기기 이전은 이미 막혀 있다).
 */
object CookieVault {
    private const val KEYSTORE = "AndroidKeyStore"
    private const val ALIAS = "hoyo_cookie_v1"
    /** 저장 값 앞머리. 이것이 없으면 예전 버전이 저장한 평문 쿠키다. */
    internal const val PREFIX = "kv1:"
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128

    /** 테스트에서 바꿔 끼운다. 기기에서는 Keystore를 쓴다. */
    internal var cipher: Codec = KeystoreCodec

    interface Codec {
        fun encrypt(plain: ByteArray): ByteArray
        fun decrypt(sealed: ByteArray): ByteArray
    }

    /** 저장할 값. Keystore를 쓸 수 없으면(드물게 기기 문제) null: 부르는 쪽이 예전처럼 평문으로 둔다. */
    fun seal(cookie: String): String? = runCatching {
        PREFIX + Base64.getEncoder().encodeToString(cipher.encrypt(cookie.toByteArray(Charsets.UTF_8)))
    }.getOrNull()

    /** 저장된 값을 쿠키로. 평문(예전 값)은 그대로, 풀 수 없으면(키가 사라짐) null. */
    fun open(stored: String): String? {
        if (!isSealed(stored)) return stored
        return runCatching {
            String(cipher.decrypt(Base64.getDecoder().decode(stored.removePrefix(PREFIX))), Charsets.UTF_8)
        }.getOrNull()
    }

    fun isSealed(stored: String) = stored.startsWith(PREFIX)

    private object KeystoreCodec : Codec {
        private fun key(): SecretKey {
            val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
            (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
            generator.init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            return generator.generateKey()
        }

        override fun encrypt(plain: ByteArray): ByteArray {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, key())
            return c.iv + c.doFinal(plain)
        }

        override fun decrypt(sealed: ByteArray): ByteArray {
            require(sealed.size > IV_BYTES)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, sealed, 0, IV_BYTES))
            return c.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES)
        }
    }
}
