# Härtung von formcycle-Plugin-Maven-Projekten — Tool-Katalog

> **Zweck:** Vollständige Auflistung der Tools, die ein formcycle-Plugin-Maven-Projekt
> (Java/Kotlin-Backend + Yarn/TypeScript-Frontend, `provided`-Scope gegen die formcycle-API,
> Fat-JAR-Auslieferung, Auslieferung über den formcycle-Plugin-Store) gehärtet werden sollte.
>
> **Status-Spalte:** ✅ = im Projekt bereits aktiv · ⚠️ = teilweise / mit Lücken · ❌ = fehlt
>
> Die Statusangaben beziehen sich auf dieses Repository (Stand: [`pom.xml`](pom.xml:1),
> [`maven.yml`](.github/workflows/maven.yml:1), [`dependabot.yml`](.github/dependabot.yml:1)).

---

## 1. Geltungsbereich und Besonderheiten

Ein formcycle-Plugin ist **kein normales JAR**. Folgende Eigenschaften bestimmen, welche Tools
sinnvoll sind und welche Fallstricke entstehen:

| Eigenschaft | Konsequenz für die Härtung |
|---|---|
| Java 11, Kotlin 2.x (`jvmTarget` 11) | Tool-Versionen müssen Java 11 unterstützen (JaCoCo ≥ 0.8.12, SpotBugs ≥ 4.8, PIT ≥ 1.15). |
| `provided`-Scope gegen `de.xima.fc:*` | Diese Artefakte landen **nicht** im Fat-JAR. Ein CVE darin ist ein **Server**-Thema, kein Plugin-Thema — SBOM muss den Scope aber ausweisen. |
| Fat-JAR via `maven-assembly-plugin` | Bytecode-Scanner (SpotBugs, JaCoCo) müssen gegen `target/classes` laufen, nicht gegen das Assemblieren. |
| Plugin-Classloader (Tomcat `ParallelWebappClassLoader`) | Doppelte Klassen im Fat-JAR (Guava, Jackson, Kotlin-stdlib) sind **LinkageError-Quellen** → Enforcer-Regeln sind Sicherheitsmaßnahme, nicht Kosmetik. |
| Native Libs (JNA, Tesseract/Tess4J, llama.cpp) | Container-/Virenscanner und `jar-with-dependencies-exclude-natives.xml` müssen berücksichtigt werden; SBOM muss natives Beiwerk kennzeichnen. |
| Yarn-Berry-Monorepo (`src/main/web`) | Benötigt **eigene** Supply-Chain-Kette (npm-Audit, npm-SBOM, Lockfile-Linting). |
| Auslieferung über den formcycle-Plugin-Store | Signierung, Checksummen, Provenance und Reproduzierbarkeit sind Vertriebsanforderungen, nicht nur „nice to have“. |
| Verzahnung mit der Serverversion (`xfc.version`) | Der Upgrade-Pfad von `xfc.version` ist der eigentliche Sicherheits-Patch-Kanal (siehe [`fc-compat-check.yml`](.github/workflows/fc-compat-check.yml:1)). |

---

## 2. Master-Übersicht

### 2.1 Build-Integrität & Reproduzierbarkeit

| Tool | Zweck | Status |
|---|---|---|
| **Maven Wrapper** (`mvnw`) | Pinnt die Maven-Version, verhindert „läuft nur lokal“-Builds | ✅ [`mvnw`](mvnw:1) |
| **maven-enforcer-plugin** | Java-/Maven-Version, Dependency-Convergence, doppelte Versionen, `provided`-Bans | ✅ [`pom.xml`](pom.xml:860) |
| ↳ `banProvidedDependencies` (xima Custom-Rule) | Verhindert, dass von formcycle gelieferte Libs ins JAR wandern | ✅ [`pom.xml`](pom.xml:890) |
| ↳ `requireUpperBoundDeps` | Erzwingt höchste aufgelöste Version (keine stillen Downgrades) | ✅ [`pom.xml`](pom.xml:889) |
| ↳ **`bannedDependencies`** (Log4j, alte commons-text, `javax.*`-Konflikte) | Blockiert nachweislich verwundbare/nicht erlaubte Artefakte **im POM** | ❌ fehlt |
| ↳ **`requireReleaseDeps` + `requirePluginVersions`** | Keine SNAPSHOT-Abhängigkeiten in Release-Builds | ⚠️ `requirePluginVersions` ✅, `requireReleaseDeps` ❌ |
| ↳ **`requireProfileIdsExist` / `banTransitiveDependencies`** | Schutz vor Tippfehler-Profilen und ungewollten transitiven Pfaden | ❌ fehlt |
| **flatten-maven-plugin** | Saubere, CI-freundliche POMs (kein `${revision}`-Leak) | ❌ fehlt |
| **`project.build.outputTimestamp`** | Reproduzierbare Builds (bit-identisches JAR) | ❌ fehlt — kollidiert mit `Build-Timestamp`-Manifesteintrag ([`pom.xml`](pom.xml:1326)) |
| **maven-artifact-plugin** (`buildinfo`) | Signierbare Build-Info (SLSA-Vorstufe) | ❌ fehlt |
| **maven-build-cache-extension** | Deterministischer Build-Cache, Cache-Poisoning-Schutz | ❌ fehlt |
| **`.mvn/maven.config` / `jvm.config`** | Erzwingt Flags (`-Dmaven.wagon.http.ssl.insecure=false`, `-T1C`) für **alle** Entwickler | ⚠️ Verzeichnis vorhanden |
| **versions-maven-plugin** | Kontrollierte, nachvollziehbare Update-PRs | ❌ fehlt |
| **maven-dependency-plugin `analyze-only`** (`failOnWarning`) | Findet unbenutzte/deklarierte-aber-fehlende Abhängigkeiten | ❌ fehlt ([`pom.xml`](pom.xml:1280) nutzt nur `unpack`) |
| **Repository-Härtung** (HTTPS, `checksumPolicy=fail`, gespiegeltes `settings.xml`) | Kein HTTP/Man-in-the-Middle beim Auflösen | ⚠️ Repos definiert ([`pom.xml`](pom.xml:397)), Policy ungeprüft |

### 2.2 Statische Code-Analyse

| Tool | Zweck | Status |
|---|---|---|
| **Spotless** (ktfmt + Biome + sortPom) | Einheitliches Format — Grundlage jeder Diff-Prüfung | ✅ [`pom.xml`](pom.xml:806) |
| **git-build-hook** (`pre-commit`) | Format-Check vor dem Commit | ✅ [`pom.xml`](pom.xml:767), [`hooks/pre-commit`](hooks/pre-commit:1) |
| **detekt** (Kotlin) | Komplexität, Exceptions, Magic Numbers, Security-Regelsatz | ❌ fehlt |
| **ktlint** (via Spotless-Alternative) | Zweiter, unabhängiger Kotlin-Stil-Check | ❌ fehlt (ktfmt deckt Stil, nicht Analyse) |
| **SpotBugs + findsecbugs-plugin** | Bytecode-Analyse **mit Security-Fokus** (XXE, Path-Traversal, schwache Krypto, `Runtime.exec`, unsichere Deserialisierung) | ❌ fehlt |
| **PMD** (`category/java/security.xml`) | Quellcode-Regeln, u. a. `HardCodedCryptoKey`, `InsecureCookie` | ❌ fehlt |
| **Checkstyle** | Javadoc-/Import-/Namensdisziplin (nur Java-Anteile) | ❌ fehlt |
| **ArchUnit** | Architektur-Regeln als Test („Kotlin-Logik darf nicht auf Servlet-API zugreifen“) | ❌ fehlt |
| **Semgrep** (CI) | Sprachübergreifende Sicherheitsmuster inkl. TypeScript | ❌ fehlt |
| **SonarQube / SonarCloud** (`sonar-maven-plugin`) | Server-seitige Qualitäts-/Security-Gates, Kotlin-Support, Taint-Analyse | ❌ fehlt |
| **CodeQL** (GitHub) | Datenfluss-/Taint-Analyse für Java/Kotlin + TypeScript | ❌ fehlt (kein Workflow) |
| **Error Prone / NullAway** | Compile-Time-Bugs (nur Java-Anteile, im Kotlin-Projekt begrenzt) | ❌ fehlt |

### 2.3 Tests & Coverage

| Tool | Zweck | Status |
|---|---|---|
| **JUnit 5 + maven-surefire-plugin** | Unit-Tests inkl. Tree-Reporter | ✅ [`pom.xml`](pom.xml:1244) |
| **MockK** | Kotlin-Mocking | ✅ [`pom.xml`](pom.xml:188) |
| **JaCoCo** (`prepare-agent` + `report`) | Coverage-Erfassung + HTML/XML-Report | ✅ [`pom.xml`](pom.xml:1222) |
| **JaCoCo `check` (Coverage-Gate)** | **Bricht den Build bei zu niedriger Coverage** — der eigentliche Härtungseffekt | ❌ fehlt |
| **JaCoCo Excludes für generierten Code** | `model/Constants.kt`, `EMessageKey.kt`, `CodbiConfigTemplate.kt`, `*_templates` nicht mitzählen | ❌ fehlt |
| **maven-failsafe-plugin** | Integrations-/Server-Tests (`*IT`) getrennt von Unit-Tests | ❌ fehlt (nur surefire) |
| **PIT / pitest** (`pitest-junit5-plugin`) | Mutationstesting — prüft, ob Tests Fehler **finden** | ❌ fehlt |
| **AssertJ / jqwik** | Lesbare Assertions, Property-Based-Tests für Parser/EP-Evaluator | ❌ fehlt |
| **GreenMail** | SMTP-/IMAP-Testserver für Mail-Workflow-Nodes | ✅ [`pom.xml`](pom.xml:1546) (Profil `mailserver`) |
| **WireMock** | Deterministische HTTP-Node-Tests ohne echtes Zielsystem | ❌ fehlt |
| **Jacoco-Report → Sonar/Codecov** | Trend und Gate im PR sichtbar | ❌ fehlt |

### 2.4 Supply-Chain & CVE-Scanning

| Tool | Zweck | Status |
|---|---|---|
| **OWASP Dependency-Check** | CVE-Abgleich gegen NVD/OSS-Index, `failBuildOnCVSS=7` | ✅ [`pom.xml`](pom.xml:582), [`maven.yml`](.github/workflows/maven.yml:43) |
| ↳ **Suppression-Governance** | [`owasp-suppressions.xml`](owasp-suppressions.xml:1) ist leer — braucht Prozess (Begründung, Ablaufdatum, Review) | ⚠️ Datei vorhanden, Prozess fehlt |
| ↳ **NVD-API-Key + DB-Caching** | Ohne Key: Rate-Limits, veraltete Datenbank, falsch-negative Ergebnisse | ❌ fehlt |
| **CycloneDX SBOM** (`makeAggregateBom`) | Software Bill of Materials inkl. `provided`/`test` | ✅ [`pom.xml`](pom.xml:1386) |
| ↳ **SBOM-Validierung + Anhang ans Release** | `cyclonedx:validate`, SBOM als Release-Asset, nicht nur CI-Artefakt | ⚠️ Artefakt-Upload ✅ ([`maven.yml`](.github/workflows/maven.yml:62)), Release-Anhang ❌ |
| **OWASP Dependency-Track** | Kontinuierliche SBOM-Überwachung (auch nach Release) | ❌ fehlt |
| **Dependabot** (Maven, npm, GitHub Actions) | Automatisierte Update-PRs, gruppiert | ✅ [`dependabot.yml`](.github/dependabot.yml:1) |
| ↳ **Dependabot Security Updates + `groups` für Security** | Behebt aktiv ausgenutzte CVEs unabhängig vom Wochenrhythmus | ⚠️ Version-Updates ✅, Security-Gruppierung ❌ |
| **Renovate** (Alternative/Ergänzung) | Feingranulare Regeln, Auto-Merge für Patch, `osvVulnerabilityAlerts` | ❌ fehlt |
| **OSV-Scanner** (`google/osv-scanner`) | Ergänzende CVE-Quelle, sehr schnell, offene Datenbank | ❌ fehlt |
| **Trivy / Grype + Syft** | Scannt Dateisystem, Fat-JAR-Inhalt und (falls vorhanden) Container | ❌ fehlt |
| **Snyk Open Source / Socket.dev** | PR-Kommentar mit Fix-PR, Schutz vor bösartigen Paketen | ❌ fehlt |
| **`actions/dependency-review-action`** | **Blockiert PRs**, die neue verwundbare Abhängigkeiten einführen | ❌ fehlt |
| **OpenSSF Scorecard** | Bewertet Repo-Härtung (Branch-Protection, Signed Commits, Pinning) | ❌ fehlt |
| **JFrog Xray** (xima Artifactory) | Server-seitiger Gate im `fc-plugin-dev`-Repo | ⚠️ infrastrukturell, nicht im Repo |

### 2.5 Secrets & Code-Scanning

| Tool | Zweck | Status |
|---|---|---|
| **GitHub Secret Scanning + Push Protection** | Verhindert committete Tokens/Keys | ⚠️ repo-seitig zu aktivieren |
| **Gitleaks** (Pre-Commit + CI) | Lokale und CI-Erkennung von Secrets | ❌ fehlt |
| **TruffleHog** | Verifizierte Secrets (API-Calls gegen Anbieter) | ❌ fehlt |
| **CodeQL `security-and-quality`** | Siehe 2.2 | ❌ fehlt |
| **`grep`-basierte Hausregeln** (z. B. Passwort-Logging) | [`SECURITY.md`](SECURITY.md:1) fordert „never commit secrets“ | ⚠️ nur dokumentiert |

> Hinweis: Der [`AI-PROXY-API-REFERENCE.md`](AI-PROXY-API-REFERENCE.md:1) enthält
> Beispiel-Credentials (`alice:secretpass`) — Secret-Scanner müssen so konfiguriert werden,
> dass dokumentierte Dummy-Werte nicht dauerhaft als False Positive auflaufen (Allowlist mit Pfad).

### 2.6 Frontend (Yarn / npm / TypeScript)

| Tool | Zweck | Status |
|---|---|---|
| **Yarn Berry mit committed `yarn.lock`** | Deterministische Auflösung | ✅ (`src/main/web`) |
| **Biome** (Lint + Format) | Statische Analyse der TS/JS-Pakete | ✅ [`biome.json`](src/main/web/biome.json:1) |
| **Jest** (Unit-Tests) | Frontend-Tests in allen drei Workspaces | ✅ (`jest.config.js` je Paket) |
| **TypeScript `tsc --noEmit`** | Typ-Härtung (strict) | ⚠️ vorhanden, im Build nicht als Gate |
| **`yarn npm audit --severity high`** | CVE-Gate für npm-Abhängigkeiten im Build | ❌ fehlt |
| **`lockfile-lint`** | Prüft Registry-/Integritäts-URLs im Lockfile (Supply-Chain-Angriff) | ❌ fehlt |
| **`@cyclonedx/cyclonedx-npm`** | npm-SBOM, gemerged mit dem Maven-SBOM | ❌ fehlt |
| **`yarn constraints`** | Erzwingt identische Versionen über Workspaces | ❌ fehlt |
| **`npm/pnpm` `overrides` bzw. Yarn `resolutions`** | Erzwingt gepatchte transitive Versionen | ❌ fehlt |
| **`enableScripts: false` + `ignore-scripts`** | Verhindert Install-Skript-Ausführung fremder Pakete (Shai-Hulud-Klasse) | ❌ fehlt |
| **ESLint (`eslint-plugin-security`, `no-unsanitized`)** | Ergänzend zu Biome: DOM-XSS-Muster | ❌ fehlt |
| **`esbuild`-Metafile-Check** | Bundle-Inhalte reviewbar (keine ungewollten Node-Polyfills) | ⚠️ implizit |

### 2.7 Runtime-/Code-Härtung im Plugin

| Tool / Mechanismus | Zweck | Status |
|---|---|---|
| **OWASP Java HTML Sanitizer** | Whitelist-Sanitizing von Admin-HTML (RTE-Inhalte) | ✅ Dependency ([`pom.xml`](pom.xml:308)) |
| **jsoup mit SafeList** | Zweite Verteidigungslinie für HTML→Text | ✅ Dependency ([`pom.xml`](pom.xml:313)) |
| **Jackson ohne Default Typing** | Verhindert Deserialisierungs-Gadgets | ⚠️ prüfen (`jackson-module-kotlin` gebündelt) |
| **XML-Parser-Härtung** (XXE off, `FEATURE_SECURE_PROCESSING`) | Relevant für DB-Changelogs/XSLT-Export-Nodes | ❌ nicht zentralisiert |
| **`java.io.ObjectInputFilter`** | Falls je Java-Serialisierung im Plugin stattfindet | ⚠️ prüfen |
| **Log4j2-Lookup-Deaktivierung / kein Secret-Logging** | Log-Injection, Credential-Leaks in `codbi_ai_assistant_log` | ⚠️ teils in Prompts geregelt |
| **TLS-Härtung** (Trust-Store, kein `allowInvalidCertificates`-Default) | HTTP-Node darf keine unsicheren Defaults setzen | ⚠️ per Prompt geregelt, nicht per Code |
| **`minlength`/`maxlength`, Rate-Limits am Proxy (`/v1/*`)** | DoS-Schutz der AI-Proxy-Endpunkte | ⚠️ offen |
| **OWASP ASVS als Prüfkatalog** | Messbares Ziel statt Bauchgefühl | ❌ fehlt |

### 2.8 Runtime-Tests gegen eine echte formcycle-Instanz (DAST)

| Tool | Zweck | Status |
|---|---|---|
| **fc-server-maven-plugin** | Startet einen lokalen formcycle-Server mit dem Plugin | ✅ [`pom.xml`](pom.xml:1357) |
| **fc-deploy-maven-plugin** | Deployt das JAR per HTTP zum Testserver | ✅ [`pom.xml`](pom.xml:1350) |
| **OWASP ZAP (Baseline/API-Scan)** | Automatisierter DAST-Lauf gegen den laufenden Server (AI-Proxy, Servlet-Endpunkte, XSS, fehlende Header) | ❌ fehlt |
| **Nuclei / Nikto** | Ergänzende Schwachstellen-Templates | ❌ fehlt |
| **`fc-compat-check.yml`** | Regelmäßiger Abgleich gegen neue formcycle-Versionen | ✅ [`fc-compat-check.yml`](.github/workflows/fc-compat-check.yml:1) |

### 2.9 Release, Signierung, Provenance

| Tool | Zweck | Status |
|---|---|---|
| **maven-gpg-plugin** | Signierte Artefakte (`.asc`), Vertrauenskette zum Plugin-Store | ❌ fehlt |
| **Sigstore / cosign** (keyless) | Alternative/Ergänzung zur GPG-Signierung, prüfbar ohne Key-Verteilung | ❌ fehlt |
| **SHA-256-Prüfsummen** (`maven-antrun` / `checksum-maven-plugin`) | Manuelle Integritätsprüfung durch Betreiber | ❌ fehlt |
| **`actions/attest-build-provenance`** (SLSA) | Nachweis, aus welchem Commit/Workflow das JAR entstand | ❌ fehlt |
| **`maven-source-plugin` + `maven-javadoc-plugin`** | Quellen/API-Doku zum Release (Auditierbarkeit) | ⚠️ Dokka/TypeDoc ✅, klassische Artefakte ❌ |
| **`maven-changes-plugin` / git-cliff** | Maschinenlesbares Changelog je Release | ⚠️ [`CHANGELOG.md`](CHANGELOG.md:1) manuell |
| **Manifest-Audit** (`formcycle-version-requirement`, `Plugin-Key`) | Verhindert Deploy auf inkompatible Serverversionen | ✅ [`pom.xml`](pom.xml:1320) |
| **Lizenz-Compliance** (`license-maven-plugin`, `license-check`) | MIT-Header + transitive Lizenzprüfung | ❌ fehlt ([`LICENSE`](LICENSE:1) vorhanden) |

### 2.10 CI- und Repository-Härtung

| Tool / Mechanismus | Zweck | Status |
|---|---|---|
| **`step-security/harden-runner`** | Egress-Kontrolle + Audit der CI-Läufe | ❌ fehlt |
| **Action-Pinning auf Commit-SHA** | Schutz vor kompromittierten Tags (`@v4` → SHA) | ⚠️ Tags statt SHA ([`maven.yml`](.github/workflows/maven.yml:23)) |
| **Minimale `permissions:`** | Least-Privilege für `GITHUB_TOKEN` | ❌ fehlt (Default = breit) |
| **`CODEOWNERS` + Pflicht-Reviews** | Vier-Augen-Prinzip für POM/Workflows/native Libs | ✅ [`CODEOWNERS`](CODEOWNERS:1) |
| **Branch-Protection + Required Checks** | Kein Merge ohne Enforcer/OWASP/JaCoCo/CodeQL | ⚠️ repo-seitig zu prüfen |
| **Signed Commits / Tag-Protection** | Schutz der Release-Kette | ❌ prüfen |
| **`FORCE_JAVASCRIPT_ACTIONS_TO_NODE24`** | Node-Runtime-Aktualität der Actions | ✅ [`maven.yml`](.github/workflows/maven.yml:17) |
| **Build-Isolation** (`ubuntu-latest` statt Self-Hosted) | Kein persistenter Angriffsfläche | ✅ |

---

## 3. Konkrete Lücken im aktuellen POM (mit Snippet)

### 3.1 JaCoCo: Coverage-Gate ergänzen

Aktuell werden nur `prepare-agent` und `report` gebunden ([`pom.xml`](pom.xml:1222)) — der Build
bricht bei wegbrechender Testabdeckung **nicht**. Ergänzen:

```xml
<plugin>
  <groupId>org.jacoco</groupId>
  <artifactId>jacoco-maven-plugin</artifactId>
  <version>${jacoco-maven-plugin.version}</version>
  <configuration>
    <!-- Generierter Code verfälscht die Quote -->
    <excludes>
      <exclude>com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/model/Constants*</exclude>
      <exclude>com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/model/EMessageKey*</exclude>
      <exclude>com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/model/CodbiConfigTemplate*</exclude>
      <exclude>**/*_templates*/**</exclude>
    </excludes>
  </configuration>
  <executions>
    <execution>
      <id>prepare-agent</id>
      <goals><goal>prepare-agent</goal></goals>
    </execution>
    <execution>
      <id>report</id>
      <goals><goal>report</goal></goals>
      <phase>test</phase>
    </execution>
    <execution>
      <!-- HÄRTUNG: Build bricht bei Coverage-Verlust -->
      <id>check</id>
      <goals><goal>check</goal></goals>
      <phase>verify</phase>
      <configuration>
        <rules>
          <rule>
            <element>BUNDLE</element>
            <limits>
              <limit>
                <counter>INSTRUCTION</counter>
                <value>COVEREDRATIO</value>
                <minimum>0.60</minimum>
              </limit>
              <limit>
                <counter>BRANCH</counter>
                <value>COVEREDRATIO</value>
                <minimum>0.50</minimum>
              </limit>
            </limits>
          </rule>
        </rules>
      </configuration>
    </execution>
  </executions>
</plugin>
```

> Die Schwellwerte müssen aus einem echten Lauf abgeleitet werden (`target/site/jacoco/jacoco.csv`),
> sonst wird der Build rot. Erst Ist-Wert messen, dann Gate knapp darunter setzen.

### 3.2 SpotBugs + findsecbugs

```xml
<plugin>
  <groupId>com.github.spotbugs</groupId>
  <artifactId>spotbugs-maven-plugin</artifactId>
  <version>4.8.6.6</version>
  <configuration>
    <effort>Max</effort>
    <threshold>Low</threshold>
    <failOnError>true</failOnError>
    <!-- Security-Plugin: XXE, Path-Traversal, schwache Krypto, Command-Injection -->
    <plugins>
      <plugin>
        <groupId>com.h3xstream.findsecbugs</groupId>
        <artifactId>findsecbugs-plugin</artifactId>
        <version>1.13.0</version>
      </plugin>
    </plugins>
    <excludeFilterFile>spotbugs-exclude.xml</excludeFilterFile>
  </configuration>
  <executions>
    <execution>
      <id>spotbugs-check</id>
      <goals><goal>check</goal></goals>
      <phase>verify</phase>
    </execution>
  </executions>
</plugin>
```

> Kotlin erzeugt synthetische Klassen (`$default`, `Companion`) — die Exclude-Datei muss
> `**/*$default.class`, `**/*$Companion.class` und generierten Code ausnehmen, sonst ist der
> Report unbrauchbar.

### 3.3 Detekt (Kotlin) als CI-Schritt

Es gibt kein offizielles Maven-Plugin, daher als CLI:

```yaml
- name: Detekt
  run: |
    curl -sSLO https://github.com/detekt/detekt/releases/download/v1.23.8/detekt-cli-1.23.8-all.jar
    java -jar detekt-cli-1.23.8-all.jar --build-upon-default-config \
      --config config/detekt/detekt.yml \
      --input src/main/kotlin --report sarif:build/detekt.sarif
```

### 3.4 maven-failsafe-plugin (Integrationstests)

```xml
<plugin>
  <groupId>org.apache.maven.plugins</groupId>
  <artifactId>maven-failsafe-plugin</artifactId>
  <version>3.5.2</version>
  <executions>
    <execution>
      <goals><goal>integration-test</goal><goal>verify</goal></goals>
    </execution>
  </executions>
</plugin>
```

> Sinnvoll für Tests gegen `fc-server:run-ms-war` (Workflow-Nodes, Mail-Versand via GreenMail,
> Servlet-Endpunkte).

### 3.5 Ban von verwundbaren Artefakten (Enforcer)

```xml
<execution>
  <id>ban-vulnerable</id>
  <goals><goal>enforce</goal></goals>
  <configuration>
    <rules>
      <bannedDependencies>
        <excludes>
          <!-- Log4Shell-Klasse -->
          <exclude>org.apache.logging.log4j:log4j-core:[2.0,2.17.1)</exclude>
          <!-- Text4Shell -->
          <exclude>org.apache.commons:commons-text:[1.5,1.10.0)</exclude>
          <!-- Unsichere Jackson-Defaults -->
          <exclude>com.fasterxml.jackson.core:jackson-databind:[2.0,2.17.0)</exclude>
          <!-- Mehrfach gebündelte Fremdlibs -->
          <exclude>com.google.guava:guava</exclude>
        </excludes>
        <searchTransitive>true</searchTransitive>
      </bannedDependencies>
      <requireReleaseDeps>
        <message>Keine SNAPSHOT-Abhängigkeiten in Release-Builds!</message>
        <onlyWhenRelease>true</onlyWhenRelease>
      </requireReleaseDeps>
    </rules>
  </configuration>
</execution>
```

> Achtung: `guava` ist bereits über `provided` gebannt — die Regel ist trotzdem sinnvoll, weil sie
> auch transitive Pfade abdeckt ([`pom.xml`](pom.xml:333) dokumentiert genau diese LinkageError-Gefahr).

### 3.6 npm-Audit + npm-SBOM im Frontend-Build

```xml
<execution>
  <id>audit</id>
  <goals><goal>yarn</goal></goals>
  <phase>verify</phase>
  <configuration>
    <arguments>npm audit --all --recursive --severity high</arguments>
  </configuration>
</execution>
<execution>
  <id>sbom-npm</id>
  <goals><goal>yarn</goal></goals>
  <phase>package</phase>
  <configuration>
    <arguments>dlx @cyclonedx/cyclonedx-npm --output-file ${project.build.directory}/sbom/sbom-npm.json</arguments>
  </configuration>
</execution>
```

### 3.7 `project.build.outputTimestamp` für reproduzierbare Builds

```xml
<properties>
  <project.build.outputTimestamp>2026-01-01T00:00:00Z</project.build.outputTimestamp>
</properties>
```

> Danach müssen `Build-Timestamp`-Manifesteinträge ([`pom.xml`](pom.xml:1326)) entfernt oder auf
> `${project.build.outputTimestamp}` umgestellt werden — sonst ist das JAR nie bit-stabil.

### 3.8 Signierung (GPG + Sigstore)

```xml
<plugin>
  <groupId>org.apache.maven.plugins</groupId>
  <artifactId>maven-gpg-plugin</artifactId>
  <version>3.2.7</version>
  <executions>
    <execution>
      <id>sign-artifacts</id>
      <goals><goal>sign</goal></goals>
      <phase>verify</phase>
    </execution>
  </executions>
</plugin>
```

```bash
# keyless, in CI per OIDC — prüfbar ohne Schlüsselverteilung
cosign sign-blob --yes target/fc-plugin-codbi-${VERSION}.jar \
  --output-signature target/fc-plugin-codbi-${VERSION}.jar.sig \
  --output-certificate target/fc-plugin-codbi-${VERSION}.jar.pem
```

---

## 4. CI-Workflow-Ergänzungen (GitHub Actions)

```yaml
permissions:
  contents: read
  security-events: write   # CodeQL/SARIF
  id-token: write          # Sigstore / Attestations
  pull-requests: write     # dependency-review Kommentar

steps:
  - uses: step-security/harden-runner@<SHA>
    with:
      egress-policy: audit

  - uses: actions/dependency-review-action@<SHA>     # blockt neue CVEs im PR
    with:
      fail-on-severity: high

  - uses: github/codeql-action/init@<SHA>
    with:
      languages: java-kotlin, javascript-typescript
      queries: security-and-quality
  - uses: github/codeql-action/analyze@<SHA>

  - uses: gitleaks/gitleaks-action@<SHA>             # Secrets
  - uses: ossf/scorecard-action@<SHA>                # Repo-Härtung

  - uses: actions/attest-build-provenance@<SHA>      # SLSA-Provenance
    with:
      subject-path: target/fc-plugin-codbi-*.jar
```

---

## 5. Priorisierung

| Prio | Maßnahme | Wirkung | Aufwand |
|---|---|---|---|
| **P0** | JaCoCo `check`-Gate + Excludes | Verhindert stillen Testabbau | 30 min |
| **P0** | `bannedDependencies` + `requireReleaseDeps` | Blockt bekannte CVE-Artefakte im POM | 30 min |
| **P0** | SpotBugs + findsecbugs | Findet XXE/Traversal/Krypto-Fehler **vor** dem Release | 2–4 h (Excludes) |
| **P0** | NVD-API-Key + Dependency-Check-DB-Cache | Sonst ist der bestehende OWASP-Scan unzuverlässig | 1 h |
| **P0** | `actions/dependency-review-action` + `permissions:` | Verhindert CVE-Einschleppung per PR | 30 min |
| **P1** | Gitleaks (Pre-Commit + CI) + GitHub Push Protection | Secrets im Repo sind der teuerste Vorfall | 1 h |
| **P1** | `yarn npm audit` + `lockfile-lint` + `enableScripts:false` | npm-Lieferkette (größtes Risiko im Frontend) | 2 h |
| **P1** | CodeQL (java-kotlin, javascript-typescript) | Taint-Analyse, die SpotBugs nicht leistet | 1 h |
| **P1** | detekt + `tsc --noEmit` als Gate | Konsistenz + Typ-Härtung | 2 h |
| **P1** | Action-Pinning auf SHA + `harden-runner` | CI-Kompromittierung | 1 h |
| **P2** | `project.build.outputTimestamp` (reproduzierbar) | Nachvollziehbarkeit, Store-Anforderung | 2–4 h |
| **P2** | GPG **oder** cosign + SHA-256 + Provenance | Vertrauenskette zum Betreiber | 2 h |
| **P2** | SBOM als Release-Asset + `cyclonedx:validate` | Betreiber kann selbst CVEs monitoren | 1 h |
| **P2** | OWASP ZAP gegen `fc-server:run-ms-war` | Erste echte DAST-Abdeckung | 4–8 h |
| **P3** | Dependency-Track, SonarQube, Semgrep | Kontinuierliche Überwachung | Infrastruktur |
| **P3** | PIT-Mutationstesting, ArchUnit, jqwik | Testqualität statt Testquantität | Tage |

---

## 6. formcycle-spezifische Fallstricke

1. **`provided`-Scope im CVE-Report.** OWASP Dependency-Check bewertet per Default den
   aufgelösten Klassenpfad. Nach dem Lauf gegen `mvn dependency:tree -Dscope=provided` abgleichen,
   damit klar ist, welche Findings das **Plugin-JAR** und welche den **formcycle-Server** betreffen.
   Nur die JAR-Findings sind für das Release blockierend.
2. **Fat-JAR vs. Bytecode-Analyse.** JaCoCo/SpotBugs auf `target/classes` ausführen; das
   assembly-erzeugte JAR enthält duplizierte Fremdklassen und erzeugt sonst Massen-Findings.
3. **Generierter Code.** `fc-build-helper-maven-plugin` erzeugt `Constants.kt`,
   `EMessageKey.kt`, `CodbiConfigTemplate.kt` sowie `constants.ts`/`localization.ts`
   ([`pom.xml`](pom.xml:985)). Alle Scanner müssen diese Pfade ausschließen, sonst sind
   Gates sofort rot und werden abgeschaltet.
4. **Natives.** `jar-with-dependencies-exclude-natives.xml` schließt `.so`/`.dll`/`.dylib` aus.
   SBOM und Virenscan müssen diese Dateien aus dem Build-Verzeichnis scannen, nicht aus dem JAR.
5. **`mvn -Denforcer.skip` im CI.** Wird aktuell an mehreren Stellen verwendet
   ([`maven.yml`](.github/workflows/maven.yml:37)). Genau dieser Schalter darf in einem
   Release-Build **nicht** gesetzt sein — sonst laufen alle `banProvidedDependencies`-Regeln ins Leere.
6. **Kotlin + Security-Scanner.** `detekt` ersetzt SpotBugs nicht und umgekehrt: detekt sieht
   Quellcode-Muster, SpotBugs sieht Bytecode-Datenflüsse. Beide betreiben.
7. **Frontend ist Teil der Angriffsfläche.** `codbi.js`/`designer.js` werden in fremde
   Formularseiten injiziert — ein kompromittiertes npm-Paket wirkt direkt im Browser des
   Endnutzers. `enableScripts: false`, Lockfile-Integrität und `overrides` sind hier
   wichtiger als im Backend.
8. **Suppressions brauchen ein Verfallsdatum.** `owasp-suppressions.xml` ist derzeit leer; sobald
   der erste Eintrag entsteht, gehört ein `until`-Datum und ein Review-Gate (CODEOWNERS) dazu.

---

## 7. Wirkungsanalyse: Funktion, Wirkung und Herkunft jedes Tools

### 7.1 Methodik und Beleglage

Die Zuordnung „Archetype vs. selbst ergänzt" stammt **aus der Git-Historie**, nicht aus einer
Archetype-Dokumentation (der Begriff `archetype` kommt im Repo nicht vor). Ankerpunkte:

| Commit | Datum | Bedeutung |
|---|---|---|
| `49c52dc3` | 2025-02-15 | „Initial demo for code library" → **Template-/Archetype-Kern** |
| `efd35245` | 2025-02-18 | erste CI (Standard-GitHub-Template) |
| `11c0a497` | 2026-02-19 | `maven-shade-plugin` im `dev`-Profil |
| `80e73fa7` | 2026-04-01 | `dokka-maven-plugin` |
| `05b5b375` | 2026-04-12 | JaCoCo + erste echte Testsuite |
| `91456398` | 2026-06-15 | **Härtungs-Paket**: Dependabot, OWASP Dependency-Check, CycloneDX |

**Definition „wirksam"** in diesem Kapitel: Das Tool ist an eine Lifecycle-Phase gebunden **oder**
wird in CI explizit aufgerufen **und** kann den Build im Fehlerfall rot machen. Ein Tool, das nur
in `pluginManagement` steht oder nur eine Property hinterlässt, ist **deklariert, aber unwirksam**.

---

### 7.2 Archetype-Kern (im Initial-Commit enthalten)

| Tool | Was es tut | Wirksam hier? |
|---|---|---|
| **Maven Wrapper** ([`mvnw`](mvnw:1), [`mvnw.cmd`](mvnw.cmd:1), `.mvn/`) | Lädt genau Maven 3.9.9; CI und Entwickler bauen mit identischer Version. | **Ja** — CI ruft `./mvnw` ([`maven.yml`](.github/workflows/maven.yml:37)); zusätzlich per Enforcer geprüft. |
| **maven-enforcer-plugin** ([`pom.xml`](pom.xml:860)) | Erzwingt Regeln: `requireJavaVersion [11,)`, `requireMavenVersion 3.9.9`, `dependencyConvergence`, `reactorModuleConvergence`, `banDuplicatePomDependencyVersions`, `requirePluginVersions`, `requireUpperBoundDeps`. | **Teilweise** — Mojo-Defaultphase `validate`, läuft also lokal bei jedem Build; **im CI-Hauptbuild per `-Denforcer.skip` abgeschaltet** ([`maven.yml`](.github/workflows/maven.yml:37)), dort nur `enforcer:enforce -P enforce`. |
| **maven-enforcer-rule-ban-provided-dependencies** (xima, [`pom.xml`](pom.xml:864)) | Eigene Rule: verbietet Klassen im Fat-JAR, die formcycle selbst im Classpath hat (`fc-plugin-common`, per `-P enforce` auch `fc-ms-metro-gui`). Verhindert `LinkageError`/`ClassCastException` im Tomcat-`ParallelWebappClassLoader`. | **Ja**, aber nur ohne `-Denforcer.skip`. Das ist die einzige Regel, die im CI überhaupt läuft. |
| **spotless-maven-plugin** ([`pom.xml`](pom.xml:806)) | Formatiert Kotlin via ktfmt (META, 100 Zeichen), `pom.xml` via sortPom, TS/JS/JSON via Biome 1.9.4. | **Nur lokal** — keine `<executions>`, also an **keine** Phase gebunden; CI ruft nie `spotless:check`. Formatdrift passiert den CI unbemerkt. |
| **git-build-hook-maven-plugin** ([`pom.xml`](pom.xml:767)) | Installiert `hooks/pre-commit` nach `.git/hooks` beim Build. | **Ja** (Phase `initialize`). |
| **[`hooks/pre-commit`](hooks/pre-commit:1)** | Führt `./mvnw spotless:apply` aus und staged die geänderten Dateien erneut. | **Ja, aber umgehbar** (`git commit --no-verify`) und nur lokal. |
| **frontend-maven-plugin** ([`pom.xml`](pom.xml:1110)) | Installiert Node 22.14/Yarn 1.22 nach `target/`, dann `yarn install`, `yarn run build` (esbuild-Bundle), `yarn test`, `yarn run lint` (Biome, Phase `verify`), `yarn run docs` (TypeDoc, Phase `package`). | **Ja für install/build/lint/docs** — aber `yarn test` ist **abgeschaltet**: die Execution `test` in `pluginManagement` setzt `<skip>true</skip>` ([`pom.xml`](pom.xml:493)), die gleichnamige Execution im Build überschreibt nur `arguments`, nicht `skip` ([`pom.xml`](pom.xml:1160)). |
| **kotlin-maven-plugin** ([`pom.xml`](pom.xml:1200)) | Kompiliert `src/main/kotlin` (`extensions=true`, `jvmTarget` 11, `apiVersion`/`languageVersion` 2.1). | **Ja**. |
| **fc-build-helper-maven-plugin** (xima, [`pom.xml`](pom.xml:905)) | Generiert aus `i18n*.properties`/`constants.properties` die Kotlin-Typen `Constants`, `EMessageKey`, `CodbiConfigTemplate` und die TS-Dateien `constants.ts`/`localization.ts`; synct `package.json`-Versionen; räumt Yarn-Snapshots auf. | **Ja** — Grundlage dafür, dass generierter Code in Scanner-Excludes muss. |
| **properties-maven-plugin** ([`pom.xml`](pom.xml:747)) | Liest `constants.properties` mit Prefix `constants.`; liefert `${constants.plugin.key}` fürs Manifest. | **Ja** (`initialize`). |
| **build-helper-maven-plugin** ([`pom.xml`](pom.xml:786)) | Hängt `target/generated-sources` an den Compile-Pfad. | **Ja** (`generate-sources`). |
| **maven-assembly-plugin** ([`pom.xml`](pom.xml:1307)) | Baut das ausgelieferte Fat-JAR über [`jar-with-dependencies-exclude-natives.xml`](src/assembly/jar-with-dependencies-exclude-natives.xml:1), setzt `Plugin-Key`, `Plugin-Repository`, `formcycle-version-requirement`; `appendAssemblyId=false`. | **Ja** (`package`) — das ist das eigentliche Release-Artefakt. |
| **maven-jar-plugin** ([`pom.xml`](pom.xml:544)) | Erzeugt das „nackte" JAR. | **Läuft, aber funktional redundant** — das Assembly ersetzt es anschließend. |
| **maven-clean-plugin** ([`pom.xml`](pom.xml:627)) | Löscht `dist`-, Yarn- und Klassenreste; zusätzlich `selective-clean-before-compile` (`initialize`) und `selective-clean-after-build` (`package`). | **Ja, mit Nebenwirkung** — die `package`-Execution löscht alle `.class`-Dateien aus `target/classes`, inkrementelle Builds/IDE-Compiler laufen danach ins Leere. |
| **maven-compiler-plugin** ([`pom.xml`](pom.xml:1364)) | `release 11`. | **Ja**. |
| **maven-resources-plugin** ([`pom.xml`](pom.xml:550)) | Kopiert `src/main/resources` + `target/generated-resources` ins Ergebnis. | **Ja**. |
| **maven-surefire-plugin** ([`pom.xml`](pom.xml:1244)) | Führt JUnit-5-Tests aus (Report `plain`, Ordner `surefire-reports`). | **Ja** — `quietTests=true` unterdrückt allerdings die Konsolenausgabe, was Fehlerdiagnose im CI erschwert. |
| **maven-surefire-junit5-tree-reporter** ([`pom.xml`](pom.xml:1270)) | Lesbare Testbaum-Ausgabe. | **Nur kosmetisch**. |
| **maven-install-plugin** | Installiert ins lokale Repository. | **Ja**. |
| **maven-deploy-plugin** ([`pom.xml`](pom.xml:529)) | Deployt ins Remote-Repository. | **Nein** — das im Archetype vorhandene `distributionManagement` (xima Artifactory, Releases/Snapshots) wurde später **entfernt**; `mvn deploy` hat jetzt kein Ziel und schlägt fehl. |
| **maven-site-plugin** ([`pom.xml`](pom.xml:555)) | Erzeugt eine Maven-Site. | **Nein** — steht ausschließlich in `pluginManagement`, wird nie ausgeführt. |
| **Property `failsafe.report.dirname`** ([`pom.xml`](pom.xml:52)) | Sollte den Report-Pfad der Integrationstests setzen. | **Nein** — es gibt **kein** `maven-failsafe-plugin`; die Property ist ein toter Platzhalter aus dem Archetype. |
| **[`maven.yml`](.github/workflows/maven.yml:1)** | CI: JDK 11 + `./mvnw -B verify`. | **Ja** — aber Bootstrap-Commit 3 Tage nach dem Init (Standard-GitHub-Template, nicht Teil des Initial-Commits); die OWASP-/SBOM-/Fail-Steps sind später ergänzt. |

---

### 7.3 Nachträglich ergänzt (nicht Archetype)

| Tool | Was es tut | Wirksam hier? | Ergänzt in |
|---|---|---|---|
| **dokka-maven-plugin** ([`pom.xml`](pom.xml:1207)) | Erzeugt aus KDoc HTML-API-Doku des `logic`-Pakets. | **Nur in der Docs-Pipeline** (`dokka:dokka … \|\| true`, [`docs.yml`](.github/workflows/docs.yml:78)) — keine POM-Execution, und `\|\| true` schluckt jeden Fehler. | `80e73fa7` (2026-04-01) |
| **jacoco-maven-plugin** ([`pom.xml`](pom.xml:1222)) | `prepare-agent` (agent-Args für surefire) + `report` (HTML/XML/CSV unter `target/site/jacoco`). | **Daten ja, Steuerung nein** — kein `check`-Goal, also kein Coverage-Gate; kein CI-Upload des Reports. | `05b5b375` (2026-04-12) |
| **maven-shade-plugin** ([`pom.xml`](pom.xml:1428)) | Baut im `dev`-Profil zusätzlich ein Shaded JAR. | **Nur mit `-Pdev`**. | `11c0a497` (2026-02-19) |
| **exec-maven-plugin** ([`pom.xml`](pom.xml:1577)) | Startet GreenMail (SMTP 3025, REST 8025) für lokale Mail-Tests. | **Nur mit `-Pmailserver`** — Dev-Werkzeug, kein Build-Gate. | später (Profil `mailserver`) |
| **dependency-check-maven** ([`pom.xml`](pom.xml:1373)) | Gleicht alle Abhängigkeiten gegen NVD/OSS-Index ab, bricht bei `failBuildOnCVSS=7`, schreibt HTML/JSON/XML, nutzt [`owasp-suppressions.xml`](owasp-suppressions.xml:1), überspringbar via `-Dskip.owasp` (nur `dev`-Profil setzt das). | **Ja** — an `verify` gebunden ([`pom.xml`](pom.xml:1376)) und im CI als eigener Schritt mit Report-Upload plus separatem Fail-Step ([`maven.yml`](.github/workflows/maven.yml:78)). **Schwachstelle:** kein NVD-API-Key, kein DB-Cache → Rate-Limits/veraltete Daten; `provided`-Scope-Bewertung unklar. | `91456398` (2026-06-15) |
| **[`owasp-suppressions.xml`](owasp-suppressions.xml:1)** | Unterdrückt bestätigte False Positives mit Begründung. | **Verdrahtet, aber leer** → derzeit ohne Wirkung. | `91456398` (2026-06-15) |
| **cyclonedx-maven-plugin** ([`pom.xml`](pom.xml:1387)) | Erzeugt SBOM (`makeAggregateBom`, JSON, Schema 1.6) **inklusive `provided`/`system`/`test`-Scope**. | **Ja** — an `verify` gebunden; CI lädt `target/sbom/` 90 Tage hoch ([`maven.yml`](.github/workflows/maven.yml:62)). Nicht als Release-Asset angehängt, nicht validiert. | `91456398` (2026-06-15) |
| **[`dependabot.yml`](.github/dependabot.yml:1)** | Wöchentliche Update-PRs für `maven`, `npm` (`src/main/web`), `github-actions`; Gruppierung minor/patch; `@de-xima/*` ausgenommen (hängen an `xfc.version`). | **Ja** — sobald das Repo auf GitHub läuft. Es fehlt `security`-Beschleunigung für aktiv ausgenutzte CVEs. | `91456398` (2026-06-15) |

---

### 7.4 Deklariert, aber ohne Wirkung (Dead Config)

1. **`spotless` ist nicht CI-verdrahtet.** Ohne `<executions>` und ohne `spotless:check`-Schritt
   kann jeder Commit unformatiert durchlaufen; nur der lokale Hook (mit `--no-verify` umgehbar) wirkt.
2. **`yarn test` läuft nicht.** `<skip>true</skip>` aus dem `pluginManagement`
   ([`pom.xml`](pom.xml:493)) wird von der Build-Execution ([`pom.xml`](pom.xml:1160)) nicht
   überschrieben. Prüfen mit `mvnw help:effective-pom -Doutput=-`. Die 694 Frontend-Tests aus dem
   Assessment laufen damit **nicht** im Maven-Build.
3. **`maven-site-plugin`** existiert nur in `pluginManagement` — nie ausgeführt.
4. **`failsafe.report.dirname`** ohne `maven-failsafe-plugin` — Wirkung null, Integrationstests
   gibt es nicht.
5. **`maven-deploy-plugin`** hat kein Ziel mehr, seit `distributionManagement` entfernt wurde.
6. **Dokka** läuft nur in `docs.yml` und dort mit `|| true`.
7. **Enforcer** wird im CI-Hauptbuild per `-Denforcer.skip` übergangen; damit prüft der CI weder
   `dependencyConvergence` noch `requireUpperBoundDeps`.
8. **`Build-Timestamp` im Manifest** ([`pom.xml`](pom.xml:1326)) verhindert reproduzierbare
   Builds und blockiert `project.build.outputTimestamp`.

### 7.5 Ergänzend einzusetzende Tools (weder Archetype noch vorhanden)

Kuratiert, gruppiert nach Ebene. „Einbindung" = wo das Tool andockt, damit klar ist, ob es ein
Maven-Plugin, ein CI-Schritt oder ein eigenständiges CLI ist.

**Maven-Build**

| Tool | Zweck | Warum hier | Einbindung |
|---|---|---|---|
| **SpotBugs + findsecbugs** | Bytecode-Analyse mit Security-Fokus | einziges Werkzeug, das **euren** Kotlin-Code auf XXE, Path-Traversal, schwache Krypto prüft | `spotbugs-maven-plugin`, `check` an `verify` |
| **detekt** | Kotlin-Statik-Alyse (Komplexität, Exception-Handling, Security-Regelsatz) | ergänzt SpotBugs um Quellcode-Sicht; Kotlin-spezifisch | CLI im CI (kein offizielles Maven-Plugin) |
| **maven-failsafe-plugin** | Trennt Integrations- von Unit-Tests | Tests gegen `fc-server:run-ms-war` + GreenMail brauchen ein eigenes Gate | Maven-Plugin (`integration-test`, `verify`) |
| **maven-toolchains-plugin** | Pinnt das Build-JDK | Build auf JDK 21, Ziel bleibt `--release 11` → moderne Analyse-Tools nutzbar | Maven-Plugin |
| **flatten-maven-plugin** | Erzeugt konsumierbare POMs | verhindert Property-Leaks/`${revision}`-Probleme bei Veröffentlichung | Maven-Plugin |
| **maven-artifact-plugin** (`buildinfo`) | Build-Information zum Artefakt | Vorstufe zu SLSA-Provenance | Maven-Plugin |
| **versions-maven-plugin** | Zeigt/aktualisiert Versionsstände | kontrollierte Updates statt manueller Suche | Maven-Plugin |
| **maven-dependency-plugin `analyze-only`** | Findet unbenutzte/falsch deklarierte Abhängigkeiten | verkleinert die Angriffsfläche des Fat-JAR | Maven-Plugin, `failOnWarning` |
| **license-maven-plugin** | Lizenz-Header + transitive Lizenzprüfung | Pflicht für Store-Veröffentlichung (MIT) | Maven-Plugin |
| **PIT (pitest)** | Mutationstesting | prüft, ob Tests Fehler **finden** — nicht nur Code ausführen | Maven-Plugin + `pitest-junit5-plugin` |
| **ArchUnit** | Architektur-Regeln als Test | z. B. „Plugin-Logik darf Servlet-API nicht direkt nutzen“ | JUnit-5-Testabhängigkeit |
| **jqwik / AssertJ** | Property-Based-Tests, lesbare Assertions | EP-Parser und Ausdrucks-Grammatik sind prädestiniert dafür | Testabhängigkeit |

**Code- und Workflow-Analyse in CI**

| Tool | Zweck | Warum hier | Einbindung |
|---|---|---|---|
| **CodeQL** (`security-and-quality`) | Taint-Analyse Java/Kotlin **und** TypeScript | einzige Datenfluss-Analyse über Backend und Frontend hinweg | `github/codeql-action` |
| **Semgrep** | Musterbasierte Security-Regeln, viele Sprachen | deckt Kotlin + TS + Prompt-Dateien in einem Lauf ab | CI-Schritt |
| **SonarQube / SonarCloud** | Qualitäts- und Security-Gate mit Historie | Kotlin-Support, Trend statt Momentaufnahme | `sonar-maven-plugin` |
| **actionlint** | Linter für GitHub-Workflows | findet fehlerhafte `${{ }}`-Ausdrücke und falsche Matrix-Referenzen | CI-Schritt / Pre-Commit |
| **zizmor** | Security-Audit für GitHub-Actions-Workflows | erkennt ungepinnte Actions, Template-Injection, überbreite `permissions` | CI-Schritt |
| **PSScriptAnalyzer** | Statische Analyse für PowerShell | das Repo enthält ~30 `.ps1`-Skripte in [`scripts/`](scripts:1) — völlig ungeprüft | CI-Schritt |
| **shellcheck** | Analyse für Shell-Skripte | [`hooks/pre-commit`](hooks/pre-commit:1) ist `#!/bin/sh` | Pre-Commit / CI |

**Secrets**

| Tool | Zweck | Warum hier | Einbindung |
|---|---|---|---|
| **Gitleaks** | Secret-Erkennung in Commit-Historie und Diff | Key-Leaks sind der teuerste Vorfall; Beispiel-Credentials stehen bereits in der Doku | `gitleaks-action` + Pre-Commit |
| **TruffleHog** | Verifizierte Secrets (API-Call gegen den Anbieter) | unterscheidet echte von Dummy-Keys (z. B. `alice:secretpass`) | CI-Schritt |
| **GitHub Push Protection** | Blockt Secrets schon beim Push | letzte Instanz vor dem Remote | Repo-Setting |

**Supply Chain (Maven)**

| Tool | Zweck | Warum hier | Einbindung |
|---|---|---|---|
| **OSV-Scanner** | CVE-Abgleich gegen die offene OSV-Datenbank | zweite, schnellere Quelle neben Dependency-Check; erkennt auch GitHub-Advisories | CI-Schritt |
| **Renovate** | Update-Bot mit feinen Regeln | gruppiert Major-Updates, `osvVulnerabilityAlerts`, Auto-Merge für Patch | GitHub-App (Alternative/Ergänzung zu Dependabot) |
| **Syft + Grype** | SBOM-Erzeugung + Schwachstellen-Scan für Dateien/Container | erfasst das, was CycloneDX-Maven nicht sieht (Native, Frontend-Bundles) | CI-Schritt |
| **Trivy** | All-in-One-Scanner (FS, Container, SBOM, IaC) | prüft auch das fertige Fat-JAR und die SBOM selbst | CI-Schritt |
| **snyk / socket.dev** | Fix-PRs, Schutz vor bösartigen Paketen | ergänzt Dependabot um Malware-Erkennung | GitHub-App |
| **actions/dependency-review-action** | Blockt PRs mit neuen verwundbaren Abhängigkeiten | verhindert, dass eine CVE überhaupt hereinkommt | PR-Workflow |
| **Dependency-Track** | Kontinuierliches Monitoring der SBOM | findet CVEs, die **nach** dem Release bekannt werden | Server, SBOM-Upload per CI |

**Supply Chain (npm / Yarn)**

| Tool | Zweck | Warum hier | Einbindung |
|---|---|---|---|
| **`yarn npm audit`** | CVE-Gate für alle Workspaces | 4 Workspaces + Angular-Baum ohne jedes Audit | `frontend-maven-plugin` an `verify` |
| **lockfile-lint** | Prüft Registry-/Integritäts-URLs im Lockfile | würde den `xlsx`-CDN-Tarball sofort melden ([`packages/form/package.json`](src/main/web/packages/form/package.json:33)) | CI-Schritt |
| **@cyclonedx/cyclonedx-npm** | npm-SBOM | die Maven-SBOM beschreibt das Frontend nicht | `yarn dlx`, Merge mit `bom.json` |
| **eslint-plugin-security** | Security-Regeln für TS/JS | Biome `recommended` ist kein Security-Regelsatz | ESLint-Zusatzlauf |

**Release & Runtime**

| Tool | Zweck | Warum hier | Einbindung |
|---|---|---|---|
| **maven-gpg-plugin** / **cosign** | Signierte Artefakte | Vertrauenskette zum Betreiber/Plugin-Store | Maven-Plugin / CI |
| **actions/attest-build-provenance** | SLSA-Provenance | Nachweis, aus welchem Commit das JAR entstand | CI-Schritt |
| **checksum-maven-plugin** | SHA-256 je Artefakt | manuell prüfbare Integrität | Maven-Plugin |
| **minisign / cosign (verify)** | Signaturprüfung der **zur Laufzeit geladenen** Binaries | schließt die Lücke aus §9.1: llama.cpp/whisper.cpp/GGUF werden ausgeführt | im Plugin-Code (DownloadManager) |
| **OWASP ZAP** | DAST gegen den laufenden Testserver | einzige Prüfung der echten Endpunkte (AI-Proxy, Servlet) | CI gegen `fc-server:run-ms-war` |
| **Nuclei** | Template-basierte Schwachstellen-Scans | ergänzt ZAP um CVE-Templates | CI-Schritt |
| **WireMock / Testcontainers** | Deterministische Integrationstests | HTTP-Node und DB-Nodes ohne echtes Zielsystem testen | Testabhängigkeit |

**Repository-Härtung**

| Tool | Zweck | Warum hier | Einbindung |
|---|---|---|---|
| **step-security/harden-runner** | Egress-Kontrolle + Audit der CI-Läufe | Runner sind der weichste Punkt der Pipeline | erster Step jedes Workflows |
| **OpenSSF Scorecard** | Bewertet Repo-Härtung (Pinning, Branch-Protection, Reviews) | macht Verbesserungen messbar | `ossf/scorecard-action` |
| **OpenSSF Allstar** | Erzwingt Repo-Richtlinien organisational | hält Branch-Protection/`permissions` dauerhaft | GitHub-App |

**Priorität:** P0 = SpotBugs/findsecbugs, `dependency-review-action`, Gitleaks, `yarn npm audit` +
`lockfile-lint`, NVD-API-Key. P1 = CodeQL, detekt, actionlint/zizmor, OSV-Scanner, Renovate,
JaCoCo-`check`. P2 = Failsafe, GPG/cosign, Provenance, Syft/Grype/Trivy, ZAP. P3 = PIT, ArchUnit,
SonarQube, Dependency-Track, Allstar, jqwik.

---

## 8. Tool-Steckbriefe — „Was" und „Wozu", sortiert nach Sicherheitsrelevanz

Reihenfolge = **absteigender Beitrag zur Sicherheit**. „Gate" heißt: bricht den Build bei Verstoß.
Technische Details und Herkunft stehen in §7.

### 8.1 OWASP Dependency-Check — Rang 1 (das einzige echte Sicherheits-Gate)

**Was:** Software Composition Analysis. Berechnet Fingerprints (SHA-1/MD5) aller aufgelösten
Artefakte, identifiziert sie per CPE und gleicht sie gegen NVD, GitHub Advisories, RetireJS und
OSS Index ab. Ausgabe: CVE-Liste mit CVSS, betroffene Version, Fix-Version. Bricht bei
`failBuildOnCVSS=7` ([`pom.xml`](pom.xml:582)), Suppressions aus
[`owasp-suppressions.xml`](owasp-suppressions.xml:1), gebunden an `verify`
([`pom.xml`](pom.xml:1376)), im CI mit Report-Upload und separatem Fail-Job
([`maven.yml`](.github/workflows/maven.yml:78)).

**Wozu:** Es prüft den Code, den **ihr nie reviewt**. Der Großteil der ausgelieferten Bytes im
Fat-JAR stammt nicht aus diesem Repo (Tess4J/PDFBox, jsoup, Jackson, commons-*, JNA, JDBC-Treiber).
Eine CVE dort wirkt in einem besonders sensiblen Kontext: Das Plugin läuft im formcycle-Server mit
Mandanten-, Personen- und Upload-Daten und stellt zusätzlich den AI-Proxy nach außen bereit. Ohne
dieses Gate ist „wir sind gehärtet" eine Behauptung ohne Prüfinstanz.

**Gate:** **ja** — das einzige Tool im Setup, das einen Merge verhindert.

### 8.2 Dependabot — Rang 2 (macht Funde behebbar)

**Was:** GitHub-Bot mit drei getrennten Funktionen: Version-Updates (geplante PRs),
Security-Updates (PR sofort bei Advisory, unabhängig vom Zeitplan) und Alerts (nur Meldung).
Arbeitet auf Manifest/Lockfile, baut nichts. Konfiguration:
[`dependabot.yml`](.github/dependabot.yml:1) — `maven` `/`, `npm` `/src/main/web`,
`github-actions`, wöchentlich, minor/patch gruppiert, `@de-xima/*` ignoriert.

**Wozu:** Ein Scanner findet, aber repariert nicht. Ohne diesen Kanal wird jedes Finding entweder
zu einer dauerhaft roten Pipeline oder zu einer Suppression — beides schlechter als ein Merge.
Security-Updates sind der einzige Weg, eine **aktiv ausgenutzte** CVE kurzfristig zu schließen.
Der `ignore`-Block für `@de-xima/*` ist selbst sicherheitsrelevant: Diese Pakete müssen synchron
mit `xfc.version` wandern, sonst entstehen API-Brüche zwischen Plugin und Server.

**Gate:** nein (Vorschlag statt Blockade) — aber Voraussetzung dafür, dass 8.1 nicht dauerhaft rot ist.

### 8.3 CycloneDX — Rang 3 (Voraussetzung für Reaktion)

**Was:** Erzeugt eine SBOM (JSON, Schema 1.6) in `target/sbom` inklusive `provided`/`system`/`test`
([`pom.xml`](pom.xml:604)), gebunden an `verify` ([`pom.xml`](pom.xml:1394)), im CI 90 Tage als
Artefakt ([`maven.yml`](.github/workflows/maven.yml:62)).

**Wozu:** Nachweis- und Transparenzpflicht: Betreiber im Verwaltungs- und DSGVO-Umfeld müssen
wissen, was im Plugin steckt, ohne den Quellcode zu haben. Importiert in Dependency-Track oder
Trivy wird daraus **kontinuierliches** Monitoring statt eines Scans zum Release-Zeitpunkt — man
erfährt also auch von CVEs, die erst Monate nach der Auslieferung veröffentlicht werden.
Rechtsrahmen: NTIA-Mindestanforderungen, BSI TR-03183-2, EU Cyber Resilience Act.

**Grenze:** nicht signiert, nicht an das Release angehängt, nie validiert; npm-Frontend und native
Binaries fehlen — die SBOM ist damit unvollständig als Beweismittel.

**Gate:** nein (reine Dokumentation).

### 8.4 Biome — Rang 4 (statische Analyse des Frontends)

**Was:** Rust-Toolchain mit drei Modi: `biome format`, `biome lint`, `biome check`. Hier **doppelt**
eingesetzt: als Formatter über Spotless ([`pom.xml`](pom.xml:850), Version 1.9.4, `configPath`
`src/main/web`) und als **Linter** je Workspace (`biome lint --config-path ../.. src __tests__
__mocks__`, z. B. [`packages/form/package.json`](src/main/web/packages/form/package.json:14)),
aggregiert über `yarn workspaces foreach run lint` und im Maven-Build an `verify` gebunden
([`pom.xml`](pom.xml:1173)). Regelwerk: [`biome.json`](src/main/web/biome.json:21) —
`recommended: true` plus `noRestrictedGlobals` (verbietet `$`), `noParameterProperties`,
`useBlockStatements`, `useFragmentSyntax`.

**Wozu:** Der einzige statische Prüfer für Code, der **im Browser fremder Formularseiten** läuft.
Das Plugin injiziert `codbi.js`/`designer.js` in Seiten, in denen echte Antragsteller Daten
eingeben — Fehler dort sind unmittelbar angreifbar. Biome fängt genau die Fehlerklassen, die zu
DOM-XSS und Logikfehlern führen: `noGlobalEval`, `noDangerouslySetInnerHtml`,
`noAssignInExpressions`, `useIsNan`, `noDoubleEquals`, unerreichbarer Code und ungenutzte
Variablen (Indikator für tote Validierungen). `noRestrictedGlobals: ["$"]` erzwingt den explizit
importierten jQuery-Zugriff statt globaler Auflösung — relevant, weil formcycle jQuery global
bereitstellt.

**Gate:** **ja** — läuft bei `verify`; in `-Pdev` ist `lint` übersprungen ([`pom.xml`](pom.xml:1471)).
**Grenze:** `recommended` ist kein Security-Regelsatz (anders als `eslint-plugin-security`), es gibt
kein Taint-Tracking, und [`biome.json`](src/main/web/biome.json:12) ignoriert `__tests__/**`.
Nur `lint` ist ein Gate — `format` hängt weiterhin allein am Pre-Commit-Hook.

### 8.5 JaCoCo — Rang 5 (indirekt: Sicherheitslogik muss getestet sein)

**Was:** Bytecode-Coverage per Java-Agent (`prepare-agent` → `jacoco.exec`), Report aus Klassen +
Ausführungsdaten ([`pom.xml`](pom.xml:1222)). Kein `check`, keine Excludes.

**Wozu:** Kein eigener Sicherheitsbeitrag, sondern ein **Regressions**-Werkzeug: Es macht sichtbar,
ob die sicherheitskritischen Pfade überhaupt durch Tests erreicht werden — HTML-Whitelists des
Sanitizers, Pfad-/Dateinamen-Validierung bei Uploads, Auth-Prüfung im AI-Proxy, Berechtigungs-
prüfungen der Workflow-Nodes. Ungetestete Validierungslogik ist die häufigste Ursache für Bypässe,
weil sie unbemerkt „optimiert" wird. Wirkung entsteht aber erst mit `check`-Schwellen; derzeit ist
es reine Beobachtung.

**Gate:** nein.

### 8.6 Spotless — Rang 6 (Hygiene, kein Sicherheitsbeitrag)

**Was:** Meta-Formatter für Kotlin (ktfmt `META`), `pom.xml` (sortPom) und TS/JS/JSON (Biome)
([`pom.xml`](pom.xml:806)) — ohne `<executions>`, wirksam nur über
[`hooks/pre-commit`](hooks/pre-commit:1).

**Wozu:** Sicherheit entsteht hier nur mittelbar: kleine, rein formatbedingte Diffs machen Reviews
schnell und vollständig — und das Vier-Augen-Prinzip ist der eigentliche Schutzmechanismus. Dazu
entfernt `removeUnusedImports` tote Importe, die sonst Zugriff auf entfernte APIs offen halten.
Formatierung ist aber **kein** Gate: ohne `spotless:check` in der Pipeline bleibt sie freiwillig.

**Gate:** nein (nur lokal, `--no-verify` umgehbar).

---

### 8.7 Rangfolge auf einen Blick

| Rang | Tool | Sicherheitsbeitrag | Wirkt als Gate? |
|---|---|---|---|
| 1 | **OWASP Dependency-Check** | findet CVEs in fremdem Code | **ja** (`failBuildOnCVSS=7`) |
| 2 | **Dependabot** | macht Funde behebbar, schließt aktiv ausgenutzte CVEs | nein (PR) |
| 3 | **CycloneDX** | Nachweis + kontinuierliches Monitoring nach Auslieferung | nein |
| 4 | **Biome** | statische Analyse des im Browser ausgeführten Frontends | **ja** (`verify`) |
| 5 | **JaCoCo** | misst, ob Sicherheitslogik getestet ist | nein (kein `check`) |
| 6 | **Spotless** | Review-Hygiene, entfernt tote Importe | nein |

Damit fehlt dem Setup genau das, was die drei unteren Ränge nicht leisten können: eine Analyse des
**eigenen Backend-Codes** (SpotBugs + findsecbugs, detekt) und ein Gate für die Testabdeckung.

---

### 8.8 Archetype-Check der sechs Tools

Verglichen mit dem Zustand des Initial-Commits `49c52dc3` (2025-02-15), also dem Stand, den die
Plugin-Vorlage mitbringt:

| Tool | Im Archetype enthalten? | Beleg |
|---|---|---|
| **Spotless** | **ja** | Plugin-Block mit ktfmt + sortPom + Biome sowie die Properties `ktfmt.version`, `biome.version`, `spotless-maven-plugin.version` — schon im 925-Zeilen-POM des Initial-Commits. |
| **Biome (als Formatter)** | **ja** | `<formats><format><biome>`-Block in Spotless + `biome.version` 1.9.4. |
| **Biome (als Linter)** | **ja** | [`biome.json`](src/main/web/biome.json:1) (35 Zeilen, `linter.enabled: true`) war im Initial-Commit dabei, ebenso `"lint": "biome lint --config-path ../.. src __tests__ __mocks__"` in jedem Workspace-Paket und die `lint`-Execution (`yarn run lint`) im POM. |
| **JaCoCo** | **nein** | erst `05b5b375` (2026-04-12, „Added test suite, codebase assessment, and documentation") |
| **OWASP Dependency-Check** | **nein** | erst `91456398` (2026-06-15) |
| **CycloneDX** | **nein** | erst `91456398` (2026-06-15) |
| **Dependabot** | **nein** | erst `91456398` (2026-06-15) |

**Ergebnis:** Von den sechs Härtungs-Werkzeugen gehören nur **Spotless** und **Biome** (Formatter
*und* Linter) zur Grundausstattung des Archetypes. Alle vier echten Sicherheits-Werkzeuge —
Dependency-Check, Dependabot, CycloneDX, JaCoCo — sind **nachträglich** hinzugefügt worden.

**Was der Archetype darüber hinaus von vornherein mitbringt** (Details in §7.2): Maven Wrapper
(`mvnw`/`mvnw.cmd` + `.mvn/maven.config` + `.mvn/jvm.config`), `maven-enforcer-plugin` inklusive der
xima-eigenen Rule `ban-provided-dependencies`, `git-build-hook-maven-plugin` + `hooks/pre-commit`,
`frontend-maven-plugin` (Node/Yarn/esbuild/TypeDoc), `kotlin-maven-plugin`,
`fc-build-helper-maven-plugin`, `fc-deploy-plugin-maven-plugin`, `fc-server-maven-plugin`,
`maven-assembly-plugin` (Fat-JAR), `properties-maven-plugin`, `build-helper-maven-plugin`,
`maven-surefire-plugin` + JUnit-5-Tree-Reporter sowie das `distributionManagement` auf die
xima-Artifactory.

---

## 9. Zusätzlich empfohlene Härtung (projektspezifisch)

Alles hier ist **nicht** durch ein Maven-Plugin abgedeckt — es betrifft den Code und die Betriebsart
dieses Plugins. Sortiert nach Risiko.

### 9.1 Runtime-Downloads von Binaries und Modellen — **höchstes Risiko**

**Befund:** [`DownloadManager.kt`](src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/cb/ai/commons/DownloadManager.kt:44)
*kann* SHA-256 prüfen — `expectedSha256` ist aber **optional** und kommt aus Properties. Ist die
Property leer, wird nichts geprüft (TOFU). Gleichzeitig zeigen die Default-URLs auf **veränderliche**
Ziele:

- `https://github.com/ggml-org/llama.cpp/releases/download/$release` und
  `.../whisper.cpp/releases/download` ([`LLAMA.kt`](src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/cb/ai/LLAMA.kt:151),
  [`Whisper.kt`](src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/cb/ai/Whisper.kt:74))
- `https://api.github.com/.../releases/latest` plus **automatischer Update-Check**
  ([`Standard.kt`](src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/cb/ai/llama/Standard.kt:115))
- `https://huggingface.co/Qwen/.../resolve/main/...gguf` — `main` ist ein beweglicher Branch
  ([`Standard.kt`](src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/cb/ai/llama/Standard.kt:109))
- `https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-small.bin`
  ([`Whisper.kt`](src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/cb/ai/Whisper.kt:69))
- `https://github.com/tesseract-ocr/tessdata_best/raw/main/...traineddata`
  ([`Tesseract.kt`](src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/cb/ai/Tesseract.kt:1574))
- FFmpeg von `BtbN/FFmpeg-Builds/releases/download/latest/...`
  ([`WhisperServerManager.kt`](src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/cb/ai/commons/WhisperServerManager.kt:30))

**Warum kritisch:** Hier werden **ausführbare Binaries** geladen und gestartet. Wer den
`latest`-Zeiger, den Release-Tag oder `main` beeinflussen kann, führt Code auf dem formcycle-Server
aus — das ist RCE, nicht „nur“ eine CVE.

**Was ergänzen:**

1. `expectedSha256` **verpflichtend** machen: fehlt der Hash, Download abbrechen (fail-closed statt
   fail-open). Der Code kann es bereits, nur der Default ist unsicher.
2. **Unveränderliche Referenzen** verwenden: `resolve/<commit-sha>/…` statt `resolve/main/…`,
   konkreter Release-Tag statt `releases/latest`, kein Auto-Update ohne Signaturprüfung.
3. **Signaturprüfung** zusätzlich zum Hash (minisign für llama.cpp/whisper.cpp, cosign oder
   SHA-256-Manifest aus dem Release), damit nicht auch noch das Manifest kompromittierbar ist.
4. **Host-Allowlist** (`github.com`, `objects.githubusercontent.com`, `huggingface.co`) inklusive
   Redirect-Ziel — `DownloadManager` folgt Redirects.
5. Download- und Extraktionsverzeichnis mit restriktiven Rechten; `.complete`-Marker erst nach
   erfolgreicher Prüfung setzen (ist bereits so implementiert).

### 9.2 npm-Abhängigkeit außerhalb der Registry

**Befund:** [`packages/form/package.json`](src/main/web/packages/form/package.json:33) bezieht
`"xlsx": "https://cdn.sheetjs.com/xlsx-0.20.3/xlsx-0.20.3.tgz"` — ein Tarball **direkt vom
CDN des Herstellers**, nicht aus der npm-Registry.

**Warum kritisch:** Kein `yarn npm audit`-Eintrag, keine Registry-Integrität, keine Advisory-
Abdeckung; SheetJS hatte historisch Prototype-Pollution- und ReDoS-CVEs. `lockfile-lint` würde genau
das melden — deshalb ist 9.2 auch der erste Anwendungsfall für dieses Tool.

**Was ergänzen:** Hash im Lockfile erzwingen (`--check-hash`-Modus), Risiko dokumentiert übernehmen
(Suppression mit Begründung + Ablaufdatum) oder auf eine Registry-Quelle migrieren. Ebenso den
[`canvas`-Patch](src/main/web/package.json:36) in `.yarn/patches/` als reviewed Artefakt behandeln:
ein Yarn-Patch kann beliebigen Code in eine Fremdbibliothek schreiben.

### 9.3 Secrets im laufenden Betrieb

**Befund:** Die AI-Proxy-Benutzerliste ist eine Klartextliste (`AI_Proxy_Users =
alice:secretpass`, [`AI-PROXY-API-REFERENCE.md`](AI-PROXY-API-REFERENCE.md:38)), Basic Auth über
HTTP; Provider-Keys (Brave, externe LLMs) liegen in der Plugin-Konfiguration.

**Was ergänzen:** Passwort-**Hashes** (bcrypt/Argon2) statt Klartext mit timing-safe Vergleich;
Keys nur als Referenz auf Umgebungsvariablen/Server-Keystore, nie im Formular-Feld; Rotation und
„kein Secret ins Log“ als Regel (der AI-Proxy anonymisiert bereits korrekt: SHA-256 des Usernamens,
gekürzte IP — [`AiProxy.kt`](src/main/kotlin/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/logic/cb/AiProxy.kt:965));
Rate-Limit und IP-Allowlist für `/plugin?name=CodBi_AI_Proxy`; TLS-Zwang.

### 9.4 SSRF und Egress-Kontrolle

**Befund:** Ziel-URLs für `Net.URL`-EP, `FC_HTTP_REQUEST` und den AI-Proxy sind
**anwender- bzw. modellbestimmt**; `allowInvalidCertificates` ist als Node-Option vorhanden.
`DownloadManager` folgt Redirects.

**Was ergänzen:** Allowlist statt Blocklist für ausgehende Ziele, harte Sperre für
`169.254.169.254`/link-local/`localhost`-Bereiche, kein `file:`/`jar:`/`ftp:`, Redirect-Limit,
DNS-Rebinding-Schutz (Ziel-IP **nach** Auflösung prüfen), `allowInvalidCertificates` in
Produktionskonfigurationen verbieten.

### 9.5 KI-generierter Code und SQL

**Befund:** Der Assistent schreibt HTML/JS in Element-Properties und SQL in `FC_SQL_STATEMENT`
([`formcycle-workflow-nodes.md`](src/main/resources/com/github/xima_formcycle_entwicklerkreis/fc/plugin/codbi/prompts/formcycle-workflow-nodes.md:419)).
`owasp-java-html-sanitizer` ist als Dependency vorhanden ([`pom.xml`](pom.xml:308)).

**Was ergänzen:** Sanitizer **serverseitig auf KI-Output** anwenden (nicht nur auf manuell
eingegebenes HTML) und `<script>` nur bei explizit angeforderter Funktion zulassen; SQL auf
parametrisierte Statements, read-only-Verbindung und Tabellen-Allowlist begrenzen; Formularinhalte
strikt als **Daten** behandeln (Prompt-Injection: kein Werkzeugaufruf aus einem Feldinhalt).

### 9.6 Prozess und Nachweisführung

- **VEX** (CycloneDX VEX) statt reiner Suppressions: „nicht betroffen“ ist eine Aussage, die man
  belegen und mit Ablaufdatum versehen kann.
- **[`SECURITY.md`](SECURITY.md:1)** um „Supported Versions“, Meldeweg und Reaktionszeiten ergänzen
  — ab 2026 sind für Produkte im EU-Markt Meldepflichten (CRA) zu erfüllen.
- **SBOM signieren** und als Release-Asset anhängen; `security.txt` veröffentlichen.
- **DSGVO:** Retention-Regel für `codbi_ai_assistant_log` und `codbi_ai_proxy` (die Anonymisierung
  ist bereits vorhanden), Löschjob dokumentieren.

### 9.7 Build und CI (kleine, wirksame Ergänzungen)

| Ergänzung | Wirkung |
|---|---|
| `maven-toolchains-plugin` + JDK 21 als **Build**-JDK bei `--release 11` | moderne Analyse-Tools (Error Prone, neuere SpotBugs-Versionen) nutzbar, Laufzeit bleibt 11 |
| `actions/cache` für das Dependency-Check-`data`-Verzeichnis | NVD-Download pro Lauf entfällt → verlässlichere Findings |
| `distributionManagement` wiederherstellen | sonst kein signiertes, unveränderliches Release-Artefakt möglich |
| `<checksumPolicy>fail</checksumPolicy>` explizit an beiden Repositories | `.mvn/maven.config` hat bereits `--strict-checksums` — im POM sichtbar machen |
| `permissions:` je Workflow, `environment: release` mit Pflicht-Reviewern, OIDC | Least Privilege für Token, Vier-Augen-Prinzip beim Release |
| `concurrency` + `timeout-minutes` in den Workflows | verhindert parallele Releases und hängende Läufe |

---

### 9.8 NVD-API-Key für OWASP Dependency-Check — Herkunft und Ablage

**Klarstellung:** Einen „OWASP-API-Key" gibt es nicht. OWASP stellt das Werkzeug
(OWASP Dependency-Check), die **Daten** kommen vom **NIST** — und nur dort gibt es einen Key.
Ohne Key arbeitet das Tool mit 5 Anfragen/30 s; mit Key sind es 50/30 s, was einen vollständigen
NVD-Abgleich überhaupt erst praktikabel macht.

**Woher:**

1. Formular auf <https://nvd.nist.gov/developers/request-an-api-key> ausfüllen (Name, E-Mail,
   Organisation, Verwendungszweck).
2. Bestätigungslink in der Mail anklicken.
3. Der Key kommt per Mail als UUID (z. B. `b1c2d3e4-…`). Er ist **kein** Zugangsgeheimnis im engeren
   Sinne — er hebt nur das Rate-Limit an — gehört aber trotzdem nicht ins Repository.

**Wo er abgelegt wird (in dieser Reihenfolge):**

| Umgebung | Ablage | Begründung |
|---|---|---|
| **CI (GitHub Actions)** | Repository-/Organisations-Secret `NVD_API_KEY` ([Settings → Secrets and variables → Actions](https://github.com/XIMA-formcycle-Entwicklerkreis/CodBi/settings/secrets/actions)), im Workflow als `env:` übergeben | GitHub maskiert den Wert automatisch in Logs; Secret ist nicht im Repo lesbar |
| **Lokale Entwickler** | `~/.m2/settings.xml` in einem **Profil** als Property `<nvd.api.key>` ([`settings.xml`](~/.m2/settings.xml) liegt außerhalb des Repos) oder als Umgebungsvariable | Kein Key im geteilten Repo, kein Key im `pom.xml` |
| **Nicht hier** | ❌ `pom.xml`, `.mvn/maven.config`, `.mvn/jvm.config`, `owasp-suppressions.xml`, `dependabot.yml`, Workflow-YAML im Klartext | Versioniert, für alle lesbar, in Forks öffentlich |

**Verdrahtung im POM** (Property bleibt im Repo, Wert nicht):

```xml
<!-- pom.xml, properties -->
<nvd.api.key></nvd.api.key>   <!-- wird von settings.xml bzw. -D überschrieben -->

<!-- pom.xml, dependency-check-maven configuration -->
<nvdApiKey>${nvd.api.key}</nvdApiKey>
<nvdApiDelay>2000</nvdApiDelay>            <!-- 2 s zwischen Anfragen -->
<nvdApiResultsPerPage>2000</nvdApiResultsPerPage>
```

**`~/.m2/settings.xml`** (lokal, nicht im Repo):

```xml
<profiles>
  <profile>
    <id>nvd</id>
    <properties>
      <nvd.api.key>HIER-DIE-UUID-EINTRAGEN</nvd.api.key>
    </properties>
  </profile>
</profiles>
<activeProfiles>
  <activeProfile>nvd</activeProfile>
</activeProfiles>
```

**CI-Schritt:**

```yaml
- name: OWASP Dependency-Check
  env:
    NVD_API_KEY: ${{ secrets.NVD_API_KEY }}
  run: ./mvnw -B dependency-check:check -DnvdApiKey="$NVD_API_KEY" -Denforcer.skip --file pom.xml
```

**Dazu gehört zwingend** das Cachen der NVD-Datenbank, sonst lädt jeder Lauf mehrere hundert
Megabyte neu:

```yaml
- uses: actions/cache@<SHA>
  with:
    path: ~/.m2/repository/org/owasp/dependency-check-data
    key: nvd-${{ github.run_id }}
    restore-keys: nvd-
```

**Optional, aber verwandt:** Sonatypes **OSS Index** ist eine *zweite* Datenquelle und hat ein
eigenes Konto (<https://ossindex.sonatype.org>). Zugangsdaten gehören dann **nicht** als Property ins
POM, sondern als Server-Eintrag in `settings.xml` mit `<ossIndexServerId>ossindex</ossIndexServerId>`
— so liest das Plugin sie aus den Credentials, ohne dass sie im POM stehen.

---

### 9.9 Werkzeuge gegen Angriffe auf die Lieferkette selbst

**Abgrenzung:** Dependency-Check, Dependabot und CycloneDX behandeln *bekannte Schwachstellen*
(CVEs). Angriffe auf die Lieferkette sind etwas anderes — sie brauchen **keine** CVE:

| Angriff | Wie er aussieht | Was ihn erkennt |
|---|---|---|
| Typosquatting | `lodahs` statt `lodash` | Socket.dev, `dependency-review` mit Allowlist |
| Dependency Confusion | internes `de.xima:*` wird aus einem öffentlichen Repo gezogen | Repository-Mirror + `bannedDependencies` |
| Kompromittierter Maintainer | neue Version eines etablierten Pakets mit Backdoor | Socket.dev, Registry-Signaturen |
| Bösartiges Install-Script | `postinstall` lädt ein Binary und startet es | `enableScripts: false`, `@lavamoat/allow-scripts`, harden-runner (Egress) |
| Manipulierter Tarball/Lockfile | geänderte URL oder Hash im Lockfile | `lockfile-lint`, `yarn.lock`-Checksummen |
| Ungepinnte CI-Action | `uses: foo/bar@v1` → Tag zeigt plötzlich auf fremden Commit | `pinact`/`ratchet`, `zizmor`, Scorecard |
| Nachträglich getauschter Download | `releases/latest` oder `resolve/main` liefert neue Bytes | minisign/cosign + SHA-256 (§9.1) |
| Manipuliertes Build-Artefakt | JAR aus fremdem Build | GPG/cosign, SLSA-Provenance, reproduzierbare Builds |

**Maven-Ebene**

| Tool | Erkennt / verhindert | Einbindung |
|---|---|---|
| **`--strict-checksums`** + `<checksumPolicy>fail</checksumPolicy>` | Artefakt stimmt nicht mit der veröffentlichten Checksumme überein | bereits in [`.mvn/maven.config`](.mvn/maven.config:1) (Archetype), Policy im POM sichtbar machen |
| **pgpverify-maven-plugin** (s4u) | fehlende/ungültige PGP-Signatur einer Abhängigkeit | Maven-Plugin, Keyring-Allowlist |
| **Repository-Mirror** (`<mirrorOf>*</mirrorOf>` in `settings.xml`) | Dependency Confusion — alles läuft über die eigene Artifactory | `settings.xml`, nicht im Repo |
| **`bannedDependencies`** | bekannte bösartige/falsche Koordinaten | `maven-enforcer-plugin` (§3.5) |
| **`maven-dependency-plugin:analyze-only`** | unbenutzte Abhängigkeiten = unnötige Angriffsfläche | Maven-Plugin |
| **`maven-artifact-plugin` (`buildinfo`) + `outputTimestamp`** | Manipulation nach dem Build nachweisbar (Reproduzierbarkeit) | Maven-Plugin |

**npm-/Yarn-Ebene**

| Tool | Erkennt / verhindert | Einbindung |
|---|---|---|
| **Socket.dev** | bösartige Pakete: Install-Scripts, Netzwerkzugriffe, Obfuskation, neue Maintainer, Typosquatting | GitHub-App auf PRs |
| **lockfile-lint** | fremde Registry-Hosts, `http://`, fehlende Integrität — meldet den `xlsx`-CDN-Tarball sofort | CI-Schritt |
| **`enableScripts: false`** bzw. **@lavamoat/allow-scripts** | `postinstall`-Ausführung (Shai-Hulud-Klasse) | `.yarnrc.yml` |
| **`npm audit signatures`** | Registry-Signaturen/Provenance der Pakete | CI-Schritt (npm-CLI; prüfen, ob mit Yarn Berry kompatibel) |
| **`packageManager` + Corepack** | Yarn-Version gepinnt und gehasht | bereits in [`package.json`](src/main/web/package.json:3) (`yarn@4.6.0`) |
| **`yarn constraints`** | unerwartete Versionssprünge über Workspaces | `yarn constraints` |

**CI-/Repo-Ebene**

| Tool | Erkennt / verhindert | Einbindung |
|---|---|---|
| **pinact** / **ratchet** | Actions mit Tag statt Commit-SHA | CLI, einmalig + CI-Check |
| **zizmor** | unpinned Actions, Template-Injection, überbreite `permissions` | CI-Schritt |
| **step-security/harden-runner** | bösartiges Build-Skript, das nach außen telefoniert (Egress-Audit/Block) | erster Step jedes Workflows |
| **actions/dependency-review-action** mit `allow-packages` | unbekannte/neue Pakete im PR (Typosquat-Schutz) | PR-Workflow |
| **OpenSSF Scorecard** | PinnedDependencies, Binary-Artifacts, Dangerous-Workflow, Token-Permissions | `ossf/scorecard-action` |
| **OpenSSF Allstar** | dauerhafte Durchsetzung von Branch-Protection/`permissions` | GitHub-App |
| **sigstore/cosign** + **actions/attest-build-provenance** + **slsa-verifier** | Echtheit und Herkunft des ausgelieferten JAR | CI + Verbraucher-Doku |
| **Dependency-Track** (Komponenten-Allowlist) | unbekannte Komponenten in der SBOM | Server + SBOM-Upload |

**Runtime-Ebene (projektspezifisch, siehe §9.1)**

| Tool | Erkennt / verhindert | Einbindung |
|---|---|---|
| **minisign** | manipulierte llama.cpp-/whisper.cpp-Binaries | `DownloadManager` |
| **cosign / SHA-256-Manifest** | getauschte GGUF-Modelle, `tessdata`, FFmpeg | `DownloadManager` |
| **Host-Allowlist + immutable Refs** | Angriff über Redirect oder `latest`/`main` | `DownloadManager` |

**Minimalset (in dieser Reihenfolge):** 1. `--strict-checksums` gesetzt lassen und
`checksumPolicy=fail` explizit machen · 2. `lockfile-lint` (deckt den CDN-Tarball) ·
3. **Socket.dev** (einziger echter Malware-Detektor im npm-Bereich) · 4. `pinact` + `zizmor`
(ungepinnte Actions) · 5. `harden-runner` (Egress-Audit) · 6. minisign/cosign für die
Runtime-Downloads.

---

## 10. Referenzen

- [Maven Enforcer — Standard Rules](https://maven.apache.org/enforcer/enforcer-rules/)
- [JaCoCo — Check Mojo](https://www.jacoco.org/jacoco/trunk/doc/check-mojo.html)
- [SpotBugs + find-sec-bugs](https://find-sec-bugs.github.io/)
- [OWASP Dependency-Check](https://jeremylong.github.io/DependencyCheck/)
- [CycloneDX Maven Plugin](https://github.com/CycloneDX/cyclonedx-maven-plugin)
- [OSSF Scorecard](https://github.com/ossf/scorecard)
- [SLSA Build Provenance](https://slsa.dev/provenance/)
- [OWASP ASVS](https://owasp.org/www-project-application-security-verification-standard/)
- [Yarn Berry — `yarn npm audit`](https://yarnpkg.com/cli/npm/audit)
