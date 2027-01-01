package com.directvc.crypto

import com.directvc.session.SessionCrypto
import com.directvc.testing.*
import kotlin.test.Test
import kotlin.test.assertFails

/** Reads a PKCS#8 key, so both apps can be checked against the same fixed values. */
internal expect fun x25519PrivateKey(pkcs8: ByteArray): EphemeralPrivateKey

/**
 * Values recorded from the Android app before this code was shared. Any difference would
 * stop new versions, old versions and Linux from understanding each other.
 */
class CryptoVectorsTest {
    private fun bytes(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test fun everyPlatformProducesTheRecordedValues() = VECTORS.forEachIndexed { index, row ->
        val (low, high, nonceLow, nonceHigh) = row.take(4).map(::bytes)
        val (ephemeralLow, ephemeralHigh) = bytes(row[6]) to bytes(row[5])
        val secret = SessionCrypto.computeSharedSecret(x25519PrivateKey(bytes(row[4])), ephemeralHigh)
        assertArrayEquals(bytes(row[7]), secret)
        val transcript = SessionCrypto.computeTranscript(low, high, nonceLow, nonceHigh, ephemeralLow, ephemeralHigh)
        assertArrayEquals(bytes(row[8]), transcript)
        val (offerer, answerer) = SessionCrypto.deriveSessionKeys(secret, transcript)
        assertArrayEquals(bytes(row[9]), offerer)
        assertArrayEquals(bytes(row[10]), answerer)

        val counter = index * 1000003L
        val message = bytes(row[11].drop(1))
        val encrypted = SessionCrypto.encryptAesGcm(offerer, counter, message)
        assertArrayEquals(bytes(row[12]), encrypted)
        assertArrayEquals(message, SessionCrypto.decryptAesGcm(offerer, counter, encrypted))
        assertFails { SessionCrypto.decryptAesGcm(offerer, counter + 1, encrypted) }
        assertFails { SessionCrypto.decryptAesGcm(answerer, counter, encrypted) }
        assertFails { SessionCrypto.decryptAesGcm(offerer, counter, encrypted.copyOf(15)) }
        encrypted[0] = (encrypted[0] + 1).toByte()
        assertFails { SessionCrypto.decryptAesGcm(offerer, counter, encrypted) }

        assertEquals(row[13], CryptoUtils.derivePairingCode(low, high, nonceLow, nonceHigh))
        assertArrayEquals(bytes(row[14]), CryptoUtils.computePairingCommitment(low, nonceLow))
        assertTrue(CryptoUtils.verifyEcdsaSignature(low, transcript, bytes(row[15])))
        assertFalse(CryptoUtils.verifyEcdsaSignature(high, transcript, bytes(row[15])))
        assertEquals(row[16], CryptoUtils.toBase64Url(low))
    }

    @Test fun ownKeysSignAndAgree() {
        val signer = SoftwareIdentitySigner()
        val data = "message".encodeToByteArray()
        assertTrue(CryptoUtils.isPublicKey(signer.publicKeyDer))
        assertTrue(CryptoUtils.verifyEcdsaSignature(signer.publicKeyDer, data, signer.sign(data)))
        assertTrue(CryptoUtils.verifyEcdsaSignature(signer.publicKeyDer, ByteArray(0), signer.sign(ByteArray(0))))
        val (a, b) = SessionCrypto.generateEphemeralX25519() to SessionCrypto.generateEphemeralX25519()
        assertArrayEquals(SessionCrypto.computeSharedSecret(a.privateKey, b.publicKeyDer), SessionCrypto.computeSharedSecret(b.privateKey, a.publicKeyDer))
        for (bad in listOf(ByteArray(0), a.publicKeyDer, signer.publicKeyDer.copyOf(90), signer.publicKeyDer.copyOf(40))) {
            assertFalse(CryptoUtils.isPublicKey(bad))
            assertFalse(CryptoUtils.verifyEcdsaSignature(bad, data, signer.sign(data)))
        }
        for (bad in listOf(ByteArray(0), signer.publicKeyDer, a.publicKeyDer.copyOf(20)))
            assertFails { SessionCrypto.computeSharedSecret(a.privateKey, bad) }
        // A point that forces an all-zero secret must never be accepted.
        assertFails { SessionCrypto.computeSharedSecret(a.privateKey, a.publicKeyDer.copyOf(12) + ByteArray(32)) }
    }

    @Test fun base64UrlHandlesEveryLengthAndRefusesOtherText() {
        for (size in 0..70) {
            val data = CryptoUtils.generateRandomNonce(size)
            val text = CryptoUtils.toBase64Url(data)
            assertArrayEquals(data, CryptoUtils.fromBase64Url(text))
            assertArrayEquals(data, CryptoUtils.fromBase64Url(text.padEnd((text.length + 3) / 4 * 4, '=')))
        }
        assertEquals("-_-_", CryptoUtils.toBase64Url(byteArrayOf(-5, -1, -65)))
        for (bad in listOf("a", "abcde", "ab+d", "ab/d", "ab d", "ab\nd", "=", "a===", "ab=c", "abcd=", "ab=", "é234"))
            assertFails { CryptoUtils.fromBase64Url(bad) }
    }

    @Test fun randomIdsAreVersion4Uuids() {
        val ids = List(50) { CryptoUtils.randomId() }
        assertEquals(50, ids.toSet().size)
        assertTrue(ids.all { Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}").matches(it) })
    }

    private companion object {
        /** Keys, nonces, X25519 pair, secret, transcript, two session keys, message, ciphertext, code, commitment, signature, base64. */
        val VECTORS = listOf(
            listOf(
                "3059301306072a8648ce3d020106082a8648ce3d0301070342000406a338c0a655824dfb3b63bd033b73850f7d5144cb9f9e667da53603e26928048c2a8219290fca5a1b34ba1c5e6984745e22c87df944a297d0ab80b6e309033f",
                "3059301306072a8648ce3d020106082a8648ce3d03010703420004b24fef79c79b3a4746a34cc28f5207053d54503c38b120d7cdff79626348486d98829b2b39e5727ef2bbe7a3ccc763ca2da603f93a3f32be82861f10b1e5325b",
                "6811c0d42a13804f7ad4c42ad646c92a30cdc20a2c6bf3fc141ac4438602b7c1",
                "0bb7a1735942a5702d49ed9fee6cfc71b83924669f0a2d71bbfd712b6a472ca9",
                "302e020100300506032b656e04220420a7c3127fb33e815ef1de977d675aa765cee355f98432ec12ad59de06479e715a",
                "302a300506032b656e0321006a5b15029f446560fa7be4d1ab2d7cdf3cb38bd55cabee49a3686741d241130d",
                "302a300506032b656e03210047cefad573861af9197404c1cdd21916022ae7c93f30e2633fe768f57339c136",
                "dddcb2ef509d2ef3e4d16de962e0b3d6fcd1d8ea0eeb29e683842033887c3168",
                "9812581cc73f1d727d0232f6a10961f6e1600de11f9e89543ef21608f88b4b9a",
                "7e7677d5874933a52762d2b3b9d5f02407a5e14487568ff10dcbf74eddec3372",
                "ad286d0a8bc815a86c5e20305b2641d9cf09c618a77a088fbe058ce2313ae6e3",
                "x",
                "db9351625d0eccebd98e7c1afce3099c",
                "51728132",
                "d03a9557179877832dc0b4d3e7d6bd7e7671512e493551d88626edde6ed05b9a",
                "3046022100beac18fe1b7588f16ca8b209fe90d2d8371d83290ed2d06b5f22fab259367b2f022100bae6b37e38b5483b89df82073647e3cc8eef65616f9a56a6319f2d2271cc6308",
                "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEBqM4wKZVgk37O2O9AztzhQ99UUTLn55mfaU2A-JpKASMKoIZKQ_KWhs0uhxeaYR0XiLIfflEopfQq4C24wkDPw"
            ),
            listOf(
                "3059301306072a8648ce3d020106082a8648ce3d0301070342000418a321408ed679ec836c2a5af2686c4fc18cb18e09ac009f62fad63c446a611538a717521b0d3b89826e10edbd0ca9596507eecc461c43761a88371d63bb9ca6",
                "3059301306072a8648ce3d020106082a8648ce3d03010703420004226d10a9120ef3ab8a8a9da74a2b95139df87daf2f519504e819b761fcd5decb2c83fc2b80a68637ba8e0195ad1fe41f20c5e2f0712b4ef453fe45c57c642d02",
                "a74bddf8834c7f8fa5e35f08c8da047b0d800c358dfc4bc93f300bab6879cd7d",
                "c0173a548cbffc931fa6cfee09480b609d138b51f06fcdcc0d50b3e6d0409d7e",
                "302e020100300506032b656e042204206574159636ec226dd46728038da445a0a7032a31d5d6c56c39bebd66fc86b3b2",
                "302a300506032b656e03210000a2e88976c509f5925c86c1cea27d915c49c21711efc12f478d1679f3dd3a31",
                "302a300506032b656e03210027341a4750be4e7271c79057ecc3788bf5b66dd15bda7363158655721cb28f21",
                "df359b555b1d7e62f8187c4911b80524fae06eb6bee08cd106dc3e623ebb3501",
                "a7f643bb3e39c155898c99e57ac2798525ea59b33dd10359e5e3d84305d70f81",
                "dbd536362cd39ca6959855cbc9c54f5f01207d6c01c117c481f71ce5223be9f0",
                "a23bf5dc0028545dbbeef044e37e3e97d4e5002e376937153077f840779a3632",
                "x68656c6c6f203168656c6c6f203168656c6c6f203168656c6c6f203168656c6c6f203168656c6c6f203168656c6c6f203168656c6c6f203168656c6c6f2031",
                "d8580b892a2b7b5b77548cf1d5d8560d9c04f078ca11a6fa2453790bff6af21602369f226a8af8ce8cff5e114efeda116fb86a04de96d6ee9195fdea6514b55e1e9bb1cbd579b62e2ecdc40d1ba995",
                "56446354",
                "87c355d99b8ccb56272c8c025e14c034becd1003a0dbbbbec666eef80bb72a2c",
                "304502203a2483d77548ecbff55e560ef6b97a817f0f558177ab1341ca7a1f77961830430221008cb83b5efb17b516c7d250aa2748673da6aaca4dda181759e94644447e009b17",
                "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEGKMhQI7WeeyDbCpa8mhsT8GMsY4JrACfYvrWPERqYRU4pxdSGw07iYJuEO29DKlZZQfuzEYcQ3YaiDcdY7ucpg"
            ),
            listOf(
                "3059301306072a8648ce3d020106082a8648ce3d03010703420004c46f276703e61beaf4ad83440798afb7416e2b9a064e99b5baf230abfc6e2a98151d6c9b5a0730ef0ba4c9f8bb3f30b77002ca325fd6bc9b1b81725f2ea35b75",
                "3059301306072a8648ce3d020106082a8648ce3d030107034200045559e5be628b27e7ed52190401f4f51e4e6c7bf07fc6888d48f5fd67157750032077e804eb689c3fe8f601373d92b1af3757625d0caaa412370c8d516ce500ec",
                "e2226d33f6e575b18a3075befb0a78da3062c8ee5b45e6d80f8fdc011da79d96",
                "bb4c12f1fbcac2c842a2b3e02b0ab0433c4b290da2514880e3b98885d05b9606",
                "302e020100300506032b656e04220420111aa9a3fd8142153f177f25cfa6ccdfa151f5f749b0f7984b851d50ea96af2c",
                "302a300506032b656e03210071f711b0240d551cf4ac95b7f5414237f3b3261d786a3dcb014a72eb9134f20b",
                "302a300506032b656e032100967b33269b2463166ef72277469113e648a896b35c9558f45647aec7eaf39e65",
                "6c7647d870a6a10702ad032bbf420023c53bc06dbcbb4b00a159e9a8e4523a52",
                "9e5befdfb7cd58cc3c6d9c7252c18820150a6d8daef320596d9539f7eef73e19",
                "f911ca50b94ba582a2fe42b45a9f041998cced162466abe22fc9584a717f921d",
                "74f99a0a7fbf0607c0766e906ffa9ae8887d92d9d7521645a92a58fe207996d5",
                "x68656c6c6f203268656c6c6f203268656c6c6f203268656c6c6f203268656c6c6f203268656c6c6f203268656c6c6f203268656c6c6f203268656c6c6f203268656c6c6f203268656c6c6f203268656c6c6f203268656c6c6f203268656c6c6f203268656c6c6f203268656c6c6f203268656c6c6f203268656c6c6f2032",
                "cb6c5103d52178faf4aae5935b2dffb20d433495336157f3c1872054bfa89ff025bef6882e04a334157f12a7a54ee4871d944ccf499dfc36174669adf4a7c20804a6cc85e6ca003b4bc62ae9a9c30391db7b180b59b7f2128ecdcabccfbc3e78702050a485bf7d30a58d20d2d230d34444918ab8c8f8bf7bd3ca6875543a5039db99a6a51833374c22d233339c5f",
                "65712082",
                "c702feac675b0c4b24aae17b8dde6f1624301361540301ec198b385faa2b4c16",
                "30460221009609ab0e4e28d558d24b78a35be27d1628731fa8579818a2a4484527755ab41b0221009d3a36210eab472e2bdf9cb01890ed627bd4e53adc860c9d4660f42675de931e",
                "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAExG8nZwPmG-r0rYNEB5ivt0FuK5oGTpm1uvIwq_xuKpgVHWybWgcw7wukyfi7PzC3cALKMl_WvJsbgXJfLqNbdQ"
            ),
            listOf(
                "3059301306072a8648ce3d020106082a8648ce3d030107034200042508b8beeb10d670cab7c555851937d52e84e7d7844be8caa47b44dcc92a63326bf1f6d941e78f17bc944dae3c9da473650708c38e1bd8ef6b68fac2b8370572",
                "3059301306072a8648ce3d020106082a8648ce3d03010703420004b1a7ff1af53d5cf605a367aad88395f829c29fc8d7617ed0db7081d2963965f776ad6f2d8fc10b828d9113a66ff06cb12cd585d2adb2dac149d9175ca781a984",
                "65eb448990b67912930bb950764625df10a9a03ff47b162ac91c651a440562ff",
                "9c2e4ab35d3f2455d770f8a06d2761996184ce66091086b1c8b7f7fb046d665b",
                "302e020100300506032b656e04220420042542468ae2a1cc05eca94d51b1f9e13dffd06c93714c32125852736eaf12c0",
                "302a300506032b656e032100c4cd442d2d4ed0244fcd957cc5926b60a305e2b5b468eaf32230a32c5e9f3b71",
                "302a300506032b656e03210063846cdb2b3b4da7578ee64bdc074dc72adb5f5bf7050adb8cb0dbaa936b165c",
                "df1d61f46a4becacd5932c1cbdbd14431566ffac4644506bbfb72a9de1831613",
                "a82dd9b1f9e11488a5981fa8a45eca3b5f5c0ab888d44b6c06ae807b96e44607",
                "2c70b415b9dd9d704faa4bf3a14dd80a3a9890edd1f9d7b674710213a6c804d2",
                "57a13f006d227dca3930ace4619a0ad0c2b42eb16886984ea3bfb3cb8b45e867",
                "x68656c6c6f203368656c6c6f203368656c6c6f203368656c6c6f203368656c6c6f203368656c6c6f203368656c6c6f203368656c6c6f203368656c6c6f203368656c6c6f203368656c6c6f203368656c6c6f203368656c6c6f203368656c6c6f203368656c6c6f203368656c6c6f203368656c6c6f203368656c6c6f203368656c6c6f203368656c6c6f203368656c6c6f203368656c6c6f203368656c6c6f203368656c6c6f203368656c6c6f203368656c6c6f203368656c6c6f2033",
                "9323add96a917d384057a25c4353ded3a233086ea71e280b3a55d63d3814496e1108cf29f6c44ae560e167819b5a6a325aa8a7ea96f1054e6d2417363e6b0e0517b05d2b0ab5ad5b58a9f467d9a04cd17dba9a8648f19f2bfc2ac6620d293a411eb53f3e5c640c34452493c535e49b8dace29fa988b22753f2f4702bab80dec5a39e9bc2317315b8c1920ecf9dcdb7667231daa51a2bfec46f1f9aa2e772e180ee5ad75c4dd442f355fc3c36aef7f2388a2f173af326747e14bea8fdc2f9607e68c5947d7d89580f8ce1675f2a",
                "18719275",
                "f58f1243103b15cbc4ddf673210f453aeff8f19457b2b6b14f3a4ce47dd4ed02",
                "304402206d6159e1efbaa112790f963e381f7d7bbd1d450ce6eb1adedac6ef671f705c160220636fdd7087bef005ef9fddae1cab1d9a4c7833a0699abecf82915e09b1c05738",
                "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEJQi4vusQ1nDKt8VVhRk31S6E59eES-jKpHtE3MkqYzJr8fbZQeePF7yUTa48naRzZQcIw44b2O9raPrCuDcFcg"
            )
        )
    }
}
