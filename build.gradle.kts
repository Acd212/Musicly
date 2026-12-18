plugins {
    id("com.android.application") version "8.13.1" apply false
    id("org.jetbrains.kotlin.android") version "2.2.20" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "2.2.20" apply false
    id("com.google.devtools.ksp") version "2.2.20-2.0.4" apply false
}

// Todo lo generado por la build vive en Cache/ (100 % regenerable).
val cacheBuild = layout.projectDirectory.dir("Cache/build")
layout.buildDirectory.set(cacheBuild.dir("root"))

subprojects {
    layout.buildDirectory.set(cacheBuild.dir(project.name))
}
