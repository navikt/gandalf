package no.nav.gandalf.service

import com.nimbusds.jose.jwk.JWK
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.RSAKey
import no.nav.gandalf.domain.RsaKeys
import no.nav.gandalf.repository.RsaKeysRepository
import org.springframework.stereotype.Component
import java.time.LocalDateTime

@Component
class RsaKeysProvider(
    private val repository: RsaKeysRepository,
) {
    @Volatile
    private var rsaKeys: RsaKeys? = null

    private val lock = Any()

    fun setKeyRotationTimeSeconds(keyRotationTimeSeconds: Long) {
        repository.setKeyRotationTimeSeconds(keyRotationTimeSeconds)
    }

    val currentRSAKey: RSAKey
        get() = keys.getCurrentKey()

    val publicJWKSet: JWKSet
        get() {
            val keys = keys
            val jwkList: MutableList<JWK> = ArrayList()
            jwkList.add(keys.getCurrentKey())
            jwkList.add(keys.getPreviousKey())
            return JWKSet(jwkList).toPublicJWKSet()
        }

    /**
     * Loads the keys when the cache is empty or expired. One request at a time loads them: on an empty table every
     * concurrent request would otherwise insert the initial row, and all but one would fail on its primary key.
     */
    private val keys: RsaKeys
        get() {
            cachedKeys()?.let { return it }
            return synchronized(lock) { cachedKeys() ?: repository.keys.also { rsaKeys = it } }
        }

    private fun cachedKeys(): RsaKeys? = rsaKeys?.takeUnless { it.expired(LocalDateTime.now()) }

    fun selfTest(): Boolean {
        publicJWKSet
        return true
    }
}
