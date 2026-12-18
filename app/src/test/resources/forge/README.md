# Фактическая диагностика kotlinc

Оба .stderr сняты без редактирования 2026-12-18 в Linux/JVM, JRE 21.0.13.
Это не Android/Termux. Команды для каждого kotlinc 1.9.22 и 2.0.21:
```sh
printf 'fun answer(): Int = missing\nfun text(): String = 42\n' > ForgeProbe.kt
kotlinc -version
kotlinc ForgeProbe.kt -include-runtime -d ForgeProbe.jar > stdout.txt 2> stderr.txt
```
Exit code = 1 в обоих прогонах. В репозитории только текст stderr; jar не создавался при ошибках и не добавлен.
Долг: снять такой же stderr на реальном Termux (у владельца не установлен), с версией компилятора,
кодом выхода и выводом после EnvironmentNoise.strip; закрепить отдельным fixture без имитации.
