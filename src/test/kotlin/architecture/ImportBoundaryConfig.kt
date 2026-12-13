package architecture

data class SourceRootRule(
    val path: String,
    val module: SourceModule,
) {
    init {
        require(path.isNotEmpty()) { "A source root path cannot be empty" }
        require(!path.endsWith('/')) { "A source root path must not end with '/': $path" }
    }
}

data class ImportBoundaryConfig(
    val mode: ScanMode,
    val roots: List<SourceRootRule>,
    val excludedRoots: List<String> = emptyList(),
    val excludedOutputRoots: List<String> = emptyList(),
) {
    init {
        val duplicated = roots.groupingBy { it.path }.eachCount().filterValues { it > 1 }.keys
        require(duplicated.isEmpty()) { "Duplicated source root rules: $duplicated" }
        val invalidExclusions = excludedRoots.filter { it.endsWith('/') }
        require(invalidExclusions.isEmpty()) { "Excluded roots must not end with '/': $invalidExclusions" }
        val invalidOutputExclusions = excludedOutputRoots.filter { it.endsWith('/') }
        require(invalidOutputExclusions.isEmpty()) {
            "Excluded output roots must not end with '/': $invalidOutputExclusions"
        }
    }
}

object ImportBoundaryConfigs {

    /**
     * The root project no longer owns production Kotlin sources, so no root source tree is
     * classified. This directory holds the scanner tooling itself and is therefore excluded
     * instead of being classified as a module source root.
     */
    const val ARCHITECTURE_TOOLING_ROOT = "src/test/kotlin/architecture"

    private val MODULE_ROOTS = listOf(
        SourceRootRule("core/src/main/kotlin", SourceModule.CORE),
        SourceRootRule("core/src/test/kotlin", SourceModule.CORE),
        SourceRootRule("configuration/src/main/kotlin", SourceModule.CONFIGURATION),
        SourceRootRule("configuration/src/test/kotlin", SourceModule.CONFIGURATION),
        SourceRootRule("locale-persistence/src/main/kotlin", SourceModule.LOCALE_PERSISTENCE),
        SourceRootRule("locale-persistence/src/test/kotlin", SourceModule.LOCALE_PERSISTENCE),
        SourceRootRule("player/src/main/kotlin", SourceModule.PLAYER),
        SourceRootRule("player/src/test/kotlin", SourceModule.PLAYER),
        SourceRootRule("commands/src/main/kotlin", SourceModule.COMMANDS),
        SourceRootRule("commands/src/test/kotlin", SourceModule.COMMANDS),
        SourceRootRule("jda-runtime/src/main/kotlin", SourceModule.JDA_RUNTIME),
        SourceRootRule("jda-runtime/src/test/kotlin", SourceModule.JDA_RUNTIME),
    )

    private val TOOLING_EXCLUSIONS = listOf(ARCHITECTURE_TOOLING_ROOT)

    /**
     * Phase 2 scans the same module roots as Phase 6. The former root Kord exception is retired,
     * so the two phases differ only in the reported [ScanMode].
     */
    fun phase2(): ImportBoundaryConfig = ImportBoundaryConfig(
        mode = ScanMode.PHASE_2,
        roots = MODULE_ROOTS,
        excludedRoots = TOOLING_EXCLUSIONS,
    )

    /**
     * Phase 6 keeps every gateway-facing vendor import inside the declared :jda-runtime adapter
     * packages and rejects any vendor import at all outside them.
     */
    fun phase6(): ImportBoundaryConfig = ImportBoundaryConfig(
        mode = ScanMode.PHASE_6,
        roots = MODULE_ROOTS,
        excludedRoots = TOOLING_EXCLUSIONS,
    )
}
