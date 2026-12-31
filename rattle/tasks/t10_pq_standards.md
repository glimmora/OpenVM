# t10_pq_standards — post-quantum cryptography stays NIST-standard and wired

## What it verifies

The post-quantum security layer (FIPS 203 ML-KEM-768, FIPS 204 ML-DSA-65,
FIPS 205 SLH-DSA-128s, shipped through Bouncy Castle) is a security
contract, not just a feature. Whatever refactors land later, these
invariants must hold:

1. **Dependency pin** — `app/build.gradle.kts` declares
   `org.bouncycastle:bcprov-jdk18on` at an **exact dotted version**
   (`1.80`-style). Floating specs — `1.+`, `1.80-SNAPSHOT`, Maven ranges
   (`[1.80,2)`), `latest` — fail the check: the PQ classes and their
   tests are verified against that exact jar, so the build must not
   silently pick up a different one.
2. **NIST parameter sets** — `PQCrypto.kt` instantiates exactly the
   standardized parameter sets — `MLKEMParameters.ml_kem_768` (FIPS 203),
   `MLDSAParameters.ml_dsa_65` (FIPS 204) and
   `SLHDSAParameters.sha2_128s` (FIPS 205) — and its documentation names
   the three FIPS standards it implements.
3. **v3 backup format** — `BackupCrypto.kt` keeps the `PLBK3` format:
   `MAGIC_V3 = "PLBK3"` and `FOOTER_MAGIC = "PQD1-MLDSA65"`, and refuses
   a footer that fails ML-DSA-65 verification (the
   `PQTamperedBackupException` type must stay).
4. **Unit-test coverage** — `PQCryptoTest.kt`, `PQKeyringTest.kt` and
   `BackupCryptoPqFooterTest.kt` exist under `app/src/test`, each with at
   least 5 `@Test` methods (the KAT-style coverage the implementation's
   KDoc promises).
5. **Legacy fallback** — `GuestPasswordVault.kt` keeps a code path that
   mentions `legacy`, so preference values written by pre-PQ app versions
   still load instead of being orphaned.
6. **No hardcoded key material** — no `.kt` file under
   `app/src/main/kotlin/com/openvm/pq/` contains a standalone hex
   literal of 64+ characters (the shape of an embedded key or seed);
   all key material is generated at runtime on the device.

## Pass criteria

All six checks hold on the tree. The pq package is new code, so nothing
is grandfathered — any hit is a real violation. No allowlist entries.
Related: t04 (repo-wide secret hygiene), t07 (test-suite conventions the
PQ tests must follow).
