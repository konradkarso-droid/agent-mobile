# Только для сгенерированных частей Kotlin. Пути, опции и имена задаёт этот
# сценарий. Снимки передаются в Base64. Ничего из собранного не запускается.
set -euo pipefail
umask 077
export JDK_JAVA_OPTIONS=-Dorg.fusesource.jansi.internal.CLibrary.disable=true
dir="$HOME/uroboros_tote/parts"
mkdir -p "$dir"
work=$(mktemp -d "$dir/tmp.XXXXXXXX")
trap 'rm -rf -- "$work"' EXIT
slot=$1
prior=$2
shift 2
[[ $slot =~ ^[0-3]$ && $# -ge 1 && $# -le 15 ]] || exit 2

# Вывод компилятора не является квитанцией. Смена компилятора или JDK
# лишает предыдущую сборку силы, даже если исходники остались прежними.
digest() { sha256sum < "$1" | cut -d' ' -f1; }
compiler=$(readlink -f "$(command -v kotlinc)")
java=$(readlink -f "$(command -v java)")
tools=$(
    {
        sha256sum "$compiler" "$java"
        for lib in "${KOTLIN_HOME:-${compiler%/*/*}}/lib" "${PREFIX:-/usr}/share/kotlin/kotlinc/lib"; do
            if [[ -f $lib/kotlin-compiler.jar ]]; then
                stat -Lc '%n %s %i %y' "$lib"/*.jar
            fi
        done
        if [[ -f ${java%/*/*}/release ]]; then cat "${java%/*/*}/release"; fi
    } | sha256sum | cut -d' ' -f1
)
if (( slot )); then
    jar="$dir/part$slot.jar"
    if [[ -f $jar && $prior == "$tools:"* && "$tools:$(digest "$jar")" == "$prior" ]]; then
        echo "REUSED $prior"
        exit 0
    fi
    files=()
    for data in "$@"; do
        file="$work/Part${slot}_${#files[@]}.kt"
        printf '%s' "$data" | base64 -d > "$file"
        files+=("$file")
    done
    timeout 60s kotlinc "${files[@]}" -module-name "part$slot" -d "$work/out.jar" >&2
    proof=$(digest "$work/out.jar")
    mv -fT "$work/out.jar" "$jar"
    echo "BUILT $tools:$proof"
else
    [[ $# == 1 ]] || exit 2
    IFS=, read -ra inputs <<< "$prior"
    (( ${#inputs[@]} >= 2 && ${#inputs[@]} <= 3 )) || exit 2
    deps=()
    for i in "${!inputs[@]}"; do
        name="part$((i+1)).jar"
        cp "$dir/$name" "$work/$name"
        [[ "$tools:$(digest "$work/$name")" == "${inputs[i]}" ]] || exit 3
        deps+=("$work/$name")
    done
    printf '%s' "$1" | base64 -d > "$work/Transform.kt"
    path=$(IFS=:; echo "${deps[*]}")
    friends=$(IFS=,; echo "${deps[*]}")
    timeout 60s kotlinc "$work/Transform.kt" -classpath "$path" "-Xfriend-paths=$friends" -d "$work/main.jar" >&2
    [[ -s $work/main.jar ]] || exit 3
    echo LINKED
fi
