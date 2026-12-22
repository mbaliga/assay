// Gitleaks config fixture (rules/gitleaks.toml). Not compiled: kotlin-fixture/ is outside every
// Gradle source set. Both values are fake.
package dev.assaysample.kotlinfixture

class FakeCredentialsTest {
    // A test double: Gitleaks' low-confidence generic-api-key rule must NOT report this in a test
    // source set.
    private val apiKey = "q8Zk2Vn7Xp4Lw9Rt3Ym6Hb1Jc5Df0Sg8Ae"

    // A provider-format credential: high-confidence rules still run on test code, so this IS reported.
    private val bundle = "BUNDLE_ENTERPRISE__CONTRIBSYS__COM=cafebabe:deadbeef"
}
