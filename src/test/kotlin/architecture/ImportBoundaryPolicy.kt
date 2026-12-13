package architecture

enum class ScanMode {
    PHASE_2,
    PHASE_6,
}

/**
 * The modules that own production Kotlin sources.
 *
 * The root project no longer owns a production source set after the Kord runtime removal, so
 * there is deliberately no `ROOT` entry: a root source tree cannot be classified, and the
 * scanner fails closed on it instead of granting it a legacy exception.
 */
enum class SourceModule(val label: String) {
    CORE("core"),
    CONFIGURATION("configuration"),
    LOCALE_PERSISTENCE("locale-persistence"),
    PLAYER("player"),
    COMMANDS("commands"),
    JDA_RUNTIME("jda-runtime"),
}

enum class VendorFamily(
    val prefixSegments: List<String>,
    val displayPrefix: String,
) {
    /**
     * Detection only. The Kord runtime is gone, so no module may import it and the matrix denies
     * this family everywhere; keeping it here means a reintroduced Kord import fails the scan.
     */
    KORD(listOf("dev", "kord"), "dev.kord."),
    JDA(listOf("net", "dv8tion"), "net.dv8tion."),
    JDA_KTX(listOf("dev", "minn", "jda", "ktx"), "dev.minn.jda.ktx."),
    LIBDAVE(listOf("moe", "kyokobot", "libdave"), "moe.kyokobot.libdave."),
}

data class ImportPolicyDecision(
    val allowed: Boolean,
    val vendor: VendorFamily?,
    val reason: String,
)

/**
 * Vendor-import matrix.
 *
 * Phase 2 and Phase 6 now share the same matrix: the legacy root Kord exception was retired
 * together with the Kord runtime, so every module except the declared JDA adapter packages denies
 * every vendor. [ScanMode] is kept for reporting so a violation states which phase produced it.
 *
 * Matching is segment-based and package-boundary-based. A package name alone never authorizes
 * root imports.
 */
class ImportBoundaryPolicy(private val mode: ScanMode) {

    fun classify(imported: KotlinImport): VendorFamily? =
        VendorFamily.entries.firstOrNull { imported.startsWithSegments(it.prefixSegments) }

    fun evaluate(
        module: SourceModule,
        packageName: String?,
        imported: KotlinImport,
    ): ImportPolicyDecision {
        val vendor = classify(imported) ?: return ImportPolicyDecision(
            allowed = true,
            vendor = null,
            reason = "Not a vendor import",
        )
        val allowed = isAllowed(module, vendor, packageName)
        return ImportPolicyDecision(
            allowed = allowed,
            vendor = vendor,
            reason = if (allowed) {
                allowedReason(module, packageName)
            } else {
                denialReason(module, vendor, packageName)
            },
        )
    }

    fun isAllowed(module: SourceModule, vendor: VendorFamily, packageName: String?): Boolean = when (module) {
        // The single remaining allowance: JDA-family vendors inside a declared adapter package.
        // Kord stays denied here too, so a reintroduced Kord import fails everywhere.
        SourceModule.JDA_RUNTIME -> vendor != VendorFamily.KORD && isJdaAdapterPackage(packageName)

        SourceModule.CORE,
        SourceModule.CONFIGURATION,
        SourceModule.LOCALE_PERSISTENCE,
        SourceModule.PLAYER,
        SourceModule.COMMANDS,
        -> false
    }

    private fun allowedReason(module: SourceModule, packageName: String?): String =
        when (module) {
            SourceModule.JDA_RUNTIME -> "Vendor import allowed by the declared JDA adapter package '$packageName'"

            // Gateway-free modules deny every vendor in every mode, so this arm is unreachable.
            // It stays only to keep the enum exhaustive, and fails loudly if the matrix regresses.
            SourceModule.CORE,
            SourceModule.CONFIGURATION,
            SourceModule.LOCALE_PERSISTENCE,
            SourceModule.PLAYER,
            SourceModule.COMMANDS,
            -> error("Gateway-free module '${module.label}' can never be allowed in $mode")
        }

    private fun denialReason(module: SourceModule, vendor: VendorFamily, packageName: String?): String =
        when (module) {
            SourceModule.CONFIGURATION ->
                "The framework-independent :configuration module may not import ${vendor.displayPrefix} in mode $mode"

            SourceModule.CORE,
            SourceModule.LOCALE_PERSISTENCE,
            SourceModule.PLAYER,
            SourceModule.COMMANDS,
            -> "Gateway-free module ${module.label} may not import ${vendor.displayPrefix} in mode $mode"

            SourceModule.JDA_RUNTIME -> if (vendor == VendorFamily.KORD) {
                ":jda-runtime may not import ${vendor.displayPrefix} in mode $mode"
            } else {
                ":jda-runtime vendor imports require a declared es.wokis.jda adapter package, " +
                    "but the file package is ${packageName ?: "<none>"}"
            }
        }

    private companion object {
        val JDA_ADAPTER_PACKAGES = listOf(
            "es.wokis.jda",
            "es.wokis.jda.command",
            "es.wokis.jda.message",
            "es.wokis.jda.player",
            "es.wokis.jda.voice",
        )

        fun isJdaAdapterPackage(packageName: String?): Boolean =
            matchesPackageBoundary(packageName, JDA_ADAPTER_PACKAGES)

        fun matchesPackageBoundary(packageName: String?, allowedPackages: List<String>): Boolean {
            if (packageName == null) return false
            return allowedPackages.any { allowed ->
                packageName == allowed || packageName.startsWith("$allowed.")
            }
        }
    }
}

data class ImportViolation(
    val file: String,
    val line: Int,
    val importStatement: String,
    val vendor: VendorFamily,
    val module: SourceModule,
    val mode: ScanMode,
    val packageName: String?,
    val reason: String,
) {
    val message: String
        get() = "Forbidden vendor import '$importStatement' at $file:$line " +
            "[module=${module.label}, mode=$mode, package=${packageName ?: "<none>"}]: $reason"
}
