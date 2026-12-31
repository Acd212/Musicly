# Entorno de desarrollo de Musicly para fish. Equivalente a env.sh.
# Detecta las herramientas locales; se puede sobrescribir con variables de entorno.
set -l _script_dir (dirname (status filename))
set -gx PROJECT_ROOT (realpath $_script_dir/..)

if not set -q ANDROID_HOME
    set -gx ANDROID_HOME $HOME/Android/Sdk
end
set -gx ANDROID_SDK_ROOT $ANDROID_HOME

# Android necesita JDK 17-21: define JAVA_HOME si tu JDK por defecto es más nuevo.

set -gx GRADLE_USER_HOME $PROJECT_ROOT/Cache/gradle-home
set -gx ANDROID_USER_HOME $PROJECT_ROOT/Cache/android-user-home
set -gx ANDROID_AVD_HOME $PROJECT_ROOT/Cache/avd

if test -x $PROJECT_ROOT/Herramientas/gradle/gradle-8.13/bin/gradle
    set -gx GRADLE_BIN $PROJECT_ROOT/Herramientas/gradle/gradle-8.13/bin/gradle
else
    set -gx GRADLE_BIN $PROJECT_ROOT/gradlew
end

if set -q JAVA_HOME
    fish_add_path --prepend $JAVA_HOME/bin
end
fish_add_path --prepend $ANDROID_HOME/platform-tools
fish_add_path --prepend $PROJECT_ROOT/Herramientas/gradle/gradle-8.13/bin
