package app.sugarwear

/** Supplies an existing session at the Keystore boundary, unavailable on the host JVM. */
@org.robolectric.annotation.Implements(CgmCredentialStore::class, isInAndroidSdk = false)
internal class PausedOverviewCredentialShadow {
    @org.robolectric.annotation.Implementation
    fun read(): StoredCgmCredentials = StoredCgmCredentials("1234", null, null, app.sugarlicious.sensor.protocol.CgmDefaultGKey.parts, null, null)
}

/** Reflect the local setup being cleared by the real cancel command. */
@org.robolectric.annotation.Implements(CgmCredentialStore::class, isInAndroidSdk = false)
internal class PairingCredentialShadow {
    @org.robolectric.annotation.RealObject
    private lateinit var store: CgmCredentialStore

    @org.robolectric.annotation.Implementation
    fun read(): StoredCgmCredentials? = if (store.hasSetupMaterial()) PausedOverviewCredentialShadow().read() else null
}
