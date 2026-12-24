package com.artemchep.keyguard.design

import androidx.compose.runtime.Composable
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.reflect.asComposableMethod
import androidx.compose.runtime.reflect.getDeclaredComposableMethod
import com.artemchep.keyguard.design.catalog.catalogEntries
import com.artemchep.keyguard.ui.writePng
import org.jetbrains.skia.Image
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Modifier
import javax.swing.SwingUtilities
import kotlin.system.exitProcess

private const val OUTPUT = "build/reports/design"
private const val STACK_TRACE_LINES = 20

private val usage = """
    |Usage: ./gradlew :common:renderDesign --args="<design> [<design> ...] [options]"
    |A design is the id of a catalog entry, or a composable without parameters: package.FileKt.Function
    |  --catalog          draw every catalog entry
    |  --list             print the catalog entries
    |  --variants=a,b     draw only these: ${DesignVariant.entries.joinToString { it.id }}
    |  --height=1600      the window height in dp, $DESIGN_HEIGHT by default
""".trimMargin()

private class DesignException(message: String) : Exception(message)

private fun fail(message: String): Nothing = throw DesignException(message)

private class Design(
    val name: String,
    val content: @Composable () -> Unit,
)

private class DesignOptions(
    val designs: List<Design>,
    val variants: List<DesignVariant>,
    val height: Int,
)

/** Draws the composables that the arguments name, see [usage]. */
fun main(args: Array<String>) {
    val success = try {
        if ("--list" in args) printCatalog() else render(parseOptions(args.toList()))
    } catch (e: DesignException) {
        System.err.println(e.message)
        false
    }
    exitProcess(if (success) 0 else 1)
}

private fun printCatalog(): Boolean {
    catalogEntries.groupBy { it.group }.forEach { (group, entries) ->
        println(group)
        entries.forEach { println("  ${it.id.padEnd(24)} ${it.useWhen}") }
    }
    return true
}

private fun parseOptions(args: List<String>): DesignOptions {
    val (flags, names) = args.partition { it.startsWith("--") }
    var designs = names.map(::findDesign)
    var variants = DesignVariant.entries.toList()
    var height = DESIGN_HEIGHT
    flags.forEach { flag ->
        val value = flag.substringAfter('=')
        when {
            flag == "--catalog" -> designs = designs + catalogEntries.map { Design(it.id, it.content) }
            flag.startsWith("--variants=") -> variants = value.split(',').map(::findVariant)
            flag.startsWith("--height=") -> height = value.toIntOrNull() ?: fail("Not a height in dp: $value")
            else -> fail("Unknown option $flag\n$usage")
        }
    }
    if (designs.isEmpty()) fail(usage)
    return DesignOptions(designs, variants, height)
}

private fun findVariant(id: String): DesignVariant = DesignVariant.entries.find { it.id == id }
    ?: fail("No variant $id. Use ${DesignVariant.entries.joinToString { it.id }}.")

private fun findDesign(name: String): Design {
    catalogEntries.find { it.id == name }
        ?.let { return Design(it.id, it.content) }
    val className = name.substringBeforeLast('.', missingDelimiterValue = "")
    val functionName = name.substringAfterLast('.')
    if (className.isEmpty()) {
        fail(
            "No catalog entry $name. The entries: ${catalogEntries.joinToString { it.id }}.\n" +
                "Name another composable as package.FileKt.Function.",
        )
    }
    val owner = try {
        Class.forName(className)
    } catch (_: ClassNotFoundException) {
        fail("No class $className. The functions of Foo.kt are in the class package.FooKt.")
    }
    val method = try {
        owner.getDeclaredComposableMethod(functionName)
    } catch (_: NoSuchMethodException) {
        val available = owner.composablesWithoutParameters()
            .ifEmpty { listOf("none") }
        fail(
            "No composable $functionName without parameters in $className. It has:\n" +
                available.joinToString("\n") { "  $it" },
        )
    }
    method.asMethod().isAccessible = true
    return Design(functionName) { method.invoke(currentComposer, null) }
}

private fun Class<*>.composablesWithoutParameters(): List<String> = declaredMethods
    .filter { Modifier.isStatic(it.modifiers) && '$' !in it.name }
    .filter { it.asComposableMethod()?.parameterCount == 0 }
    .map { it.name }
    .sorted()

private fun render(options: DesignOptions): Boolean {
    val failed = options.designs.filterNot { design ->
        try {
            var report = ""
            SwingUtilities.invokeAndWait { report = design.render(options) }
            println(report)
            true
        } catch (e: InvocationTargetException) {
            val cause = generateSequence<Throwable>(e) { (it as? InvocationTargetException)?.cause }.last()
            val trace = cause.stackTraceToString().lineSequence().take(STACK_TRACE_LINES).joinToString("\n")
            System.err.println("${design.name} failed to draw:\n$trace")
            false
        }
    }
    if (failed.isNotEmpty()) {
        System.err.println("Failed to draw: ${failed.joinToString { it.name }}")
    }
    return failed.isEmpty()
}

/** Replaces the files of the design. Returns the summary to print. */
private fun Design.render(options: DesignOptions): String {
    val folder = File(OUTPUT, name)
    folder.listFiles()?.forEach { it.delete() }
    val texts = StringBuilder()
    val warnings = mutableMapOf<String, MutableList<String>>()
    val images = mutableMapOf<DesignVariant, ByteArray>()
    val tiles = options.variants.map { variant ->
        renderDesign(variant, options.height, content) { image, roots ->
            val png = image.writePng(File(folder, "${variant.id}.png"))
            images[variant] = png
            texts.appendLine("${variant.id}, ${variant.width} x ${options.height} dp")
            texts.appendLine("   left   right     top  bottom")
            describeTexts(roots).forEach(texts::appendLine)
            texts.appendLine()
            findWarnings(roots, variant).forEach { warning ->
                warnings.getOrPut(warning.what) { mutableListOf() } += "${variant.id} ${warning.where}"
            }
            DesignTile(
                label = "${variant.id}  ${variant.width} dp",
                // The image of the scene closes with it.
                image = Image.makeFromEncoded(png),
                width = variant.width,
                height = options.height,
                contentHeight = (image.contentHeight() / DESIGN_DENSITY).toInt(),
            )
        }
    }
    drawSheet(tiles).use { it.writePng(File(folder, "sheet.png")) }
    tiles.forEach { it.image.close() }

    val summary = buildString {
        val phone = images[DesignVariant.Phone]
        if (phone != null && phone.contentEquals(images[DesignVariant.PhoneDark])) {
            appendLine("NOTE: phone-dark is the same as phone, the composable sets its own theme.")
        }
        appendLine("WARNINGS")
        if (warnings.isEmpty()) appendLine("  none")
        warnings.forEach { (what, places) ->
            appendLine("  $what")
            appendLine("    ${places.joinToString("; ")}")
        }
    }
    File(folder, "layout.txt").writeText("$texts$summary")
    val files = listOf("sheet.png", "layout.txt") + options.variants.map { "${it.id}.png" }
    return "$name\n${folder.absolutePath}: ${files.joinToString()}\n$summary"
}
