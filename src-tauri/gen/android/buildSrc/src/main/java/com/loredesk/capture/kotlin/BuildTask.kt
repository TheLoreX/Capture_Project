import java.io.File
import org.apache.tools.ant.taskdefs.condition.Os
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.logging.LogLevel
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.TaskAction
import javax.inject.Inject
import org.gradle.process.ExecOperations

abstract class BuildTask : DefaultTask() {
    @get:Inject
    abstract val execOperations: ExecOperations

    @Input
    var rootDirRel: String? = null
    @Input
    var projectDir: String? = null
    @Input
    var target: String? = null
    @Input
    var release: Boolean? = null

    @TaskAction
    fun assemble() {
        val rootDirRel = rootDirRel ?: throw GradleException("rootDirRel cannot be null")
        val target = target ?: throw GradleException("target cannot be null")
        val release = release ?: throw GradleException("release cannot be null")
        val isWindows = Os.isFamily(Os.FAMILY_WINDOWS)

        val commandArguments = mutableListOf(
            "run",
            "--",
            "tauri",
            "android",
            "android-studio-script"
        )

        if (logger.isEnabled(LogLevel.DEBUG)) {
            commandArguments.add("-vv")
        } else if (logger.isEnabled(LogLevel.INFO)) {
            commandArguments.add("-v")
        }
        if (release) {
            commandArguments.add("--release")
        }
        commandArguments.addAll(listOf("--target", target))

        execOperations.exec {
            workingDir(File(projectDir, rootDirRel))
            if (isWindows) {
                executable("cmd")
                args(listOf("/c", "npm.cmd") + commandArguments)
            } else {
                executable("npm")
                args(commandArguments)
            }
        }.assertNormalExitValue()
    }
}
