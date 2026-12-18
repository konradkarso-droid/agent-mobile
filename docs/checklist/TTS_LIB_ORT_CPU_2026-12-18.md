# TTS_LIB_ORT_CPU — 2026-12-18

## Правило
tts_lib собирает sherpa-onnx с CPU-only onnxruntime 1.28.2 из релиза
ort-cpu-1.28.2 (FetchContent-пин SHA256 до add_subdirectory). Без NNAPI EP и
ML-опсов; contrib-опсы и полный opset сохранены (vits/matcha живут на contrib).

## Проверки
- [ ] CI Android CI зелёный (сборка tts_lib с подменённым ORT).
- [ ] Размер APK уменьшился против 52 МБ (ожидание ~41-43 или меньше).
- [ ] Живой прогон голоса: ruslan отвечает в приложении и Telegram, системный синтез работает.
- [ ] Шаг «Размер APK» в CI печатает число.
