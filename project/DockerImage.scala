import sbt.*
import sbt.Keys.*
import sbtassembly.AssemblyPlugin.autoImport.*

object DockerImage {

  val dockerImage =
    taskKey[Unit]("Build the Docker image from the assembled fat jar")

  def settings(jdkVersion: String): Seq[Setting[?]] =
    Seq(
      dockerImage := Def.uncached {
        val log        = streams.value.log
        val jar        = fileConverter.value.toPath(assembly.value)
        val context    = target.value / "docker"
        val dockerfile = baseDirectory.value / "docker" / "Dockerfile"
        val tag        = s"colofabrix/homedata:${version.value}"

        IO.delete(context)
        IO.createDirectory(context)
        java.nio.file.Files.copy(jar, (context / "homedata.jar").toPath)
        java.nio.file.Files.copy(dockerfile.toPath, (context / "Dockerfile").toPath)

        log.info(s"Building Docker image $tag from ${jar.getFileName}")
        val process =
          new ProcessBuilder(
            java.util.List.of(
              "docker",
              "build",
              "-t",
              tag,
              "--build-arg",
              s"JDK_VERSION=$jdkVersion",
              context.getAbsolutePath,
            ),
          ).inheritIO().start()
        val exitCode = process.waitFor()
        if exitCode != 0 then
          sys.error(s"Docker image build failed with exit code $exitCode")
      },
    )

}
