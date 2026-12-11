import org.gradle.api.Project
import org.gradle.util.GradleVersion
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Cache the optional dependency under its release asset name across version builds. */
fun Project.downloadDependencyMod(downloadUrl: String): File? {
    val url = downloadUrl.trim()
    require(url.isNotEmpty()) { "下载链接不能为空！" }
    val directory = rootProject.file("libs")
    require(directory.isDirectory || directory.mkdirs()) { "无法创建输出目录：${directory.absolutePath}" }
    val name = url.substringBefore('?').substringBefore('#').substringAfterLast('/')
    val target = directory.resolve(name.takeIf { it.contains('.') && it.substringAfterLast('.').length >= 2 }
        ?: "downloaded-file-${System.currentTimeMillis()}.jar")
    if (target.length() > 0L) return target

    return try {
        logger.lifecycle("开始下载：$url")
        val connection = URI.create(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 30_000
            connection.setRequestProperty("User-Agent", "Gradle/${GradleVersion.current().version}")
            connection.setRequestProperty("Accept", "*/*")
            connection.instanceFollowRedirects = true
            connection.inputStream.use { Files.copy(it, target.toPath(), StandardCopyOption.REPLACE_EXISTING) }
            if (target.length() == 0L) throw IOException("下载的文件为空或损坏")
            logger.lifecycle("下载成功：${target.absolutePath}")
            target
        } finally {
            connection.disconnect()
        }
    } catch (e: Exception) {
        logger.error("下载失败：${e.message}", e)
        null
    }
}
