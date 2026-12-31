#!/usr/bin/env bash
# Entorno de desarrollo de Musicly para bash. Equivalente a env.fish.
# Detecta las herramientas locales; se puede sobrescribir con variables de entorno.
export PROJECT_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

# SDK/JDK propios del entorno de desarrollo, si existen.
# Se puede apuntar a un directorio de herramientas propio con TOOLS_DIR.
if [[ -z "${ANDROID_HOME:-}" && -n "${TOOLS_DIR:-}" && -d "$TOOLS_DIR/android-sdk" ]]; then
    export ANDROID_HOME="$TOOLS_DIR/android-sdk"
fi
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
# No usar JDK 27: el SDK de Android necesita JDK 21.
if [[ -z "${JAVA_HOME:-}" && -n "${TOOLS_DIR:-}" && -d "$TOOLS_DIR/jdk-21" ]]; then
    export JAVA_HOME="$TOOLS_DIR/jdk-21"
fi

export GRADLE_USER_HOME="$PROJECT_ROOT/Cache/gradle-home"
export ANDROID_USER_HOME="$PROJECT_ROOT/Cache/android-user-home"
export ANDROID_AVD_HOME="$PROJECT_ROOT/Cache/avd"

if [[ -x "$PROJECT_ROOT/Herramientas/gradle/gradle-8.13/bin/gradle" ]]; then
    export GRADLE_BIN="$PROJECT_ROOT/Herramientas/gradle/gradle-8.13/bin/gradle"
else
    export GRADLE_BIN="$PROJECT_ROOT/gradlew"
fi

if [[ -n "${JAVA_HOME:-}" ]]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
export PATH="$ANDROID_HOME/platform-tools:$PROJECT_ROOT/Herramientas/gradle/gradle-8.13/bin:$PATH"
