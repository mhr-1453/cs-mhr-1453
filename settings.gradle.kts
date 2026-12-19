rootProject.name = "mhr-1453-repo"

// Extension module folder is "mhr1453plus"; its CloudStream plugin name is "mhr1453+".
// New module "mahsunsports" is published as "MahsunSports".
val renamed = mapOf(
    "mhr1453plus" to "mhr1453+",
    "mahsunsports" to "MahsunSports"
)

File(rootDir, ".").eachDir { dir ->
    if (File(dir, "build.gradle.kts").exists()) {
        include(dir.name)
        renamed[dir.name]?.let { newName ->
            project(":${dir.name}").name = newName
        }
    }
}

fun File.eachDir(block: (File) -> Unit) {
    listFiles()?.filter { it.isDirectory }?.forEach { block(it) }
}
