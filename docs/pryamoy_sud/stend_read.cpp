// Стенд модуля state_read (приложение) на настоящем движке вне телефона.
//
//   stend_read dialogue модель — готовые запросы из tools/dialogue-stand.
//   stend_read sud модель — обмен учебными парами со стендом JVM.
//   stend_read chitat модель стена.txt задания.txt слой выход.bin
//     то же чтение, что в приложении (nativeReadLayerMean): для каждого задания
//     «@@имя\n<начало>\x1f<отрезок>\x1d» — среднее выхода слоя по токенам
//     отрезка; в файл подряд: [заданий][ширина] float32.
//   stend_read skorost модель с_вызовом(0|1)
//     цена спящего обратного вызова: обсчёт 512 токенов и печать 64 токенов,
//     с вызовом в контексте и без; чтение не взводится.
//
// Контекст — как у приложения на телефоне: n_ubatch 256, кэш q8_0, flash attention.
#include "llama.h"
#include "record_splice/record_splice.h"
#include "state_read/state_read.h"
#include <chrono>
#include <csignal>
#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <sstream>
#include <string>
#include <vector>

static volatile std::sig_atomic_t interrupted = 0;
static void interrupt(int) { interrupted = 1; }

static std::string slurp(const char * p) { std::ifstream f(p, std::ios::binary); std::stringstream s; s << f.rdbuf(); return s.str(); }
static double now() { return std::chrono::duration<double>(std::chrono::steady_clock::now().time_since_epoch()).count(); }

struct Item { std::string name, head, tail; };
static std::vector<Item> load_items(const char * p) {
    std::vector<Item> out; std::string s = slurp(p); size_t i = 0;
    while ((i = s.find("@@", i)) != std::string::npos) {
        size_t nl = s.find('\n', i), us = s.find('\x1f', nl), gs = s.find('\x1d', us);
        if (nl == std::string::npos || us == std::string::npos || gs == std::string::npos) break;
        out.push_back({s.substr(i + 2, nl - i - 2), s.substr(nl + 1, us - nl - 1), s.substr(us + 1, gs - us - 1)});
        i = gs + 1;
    }
    return out;
}

// Подачу собирает стенд JVM. Вход — запрос T (два сообщения) либо L
// (три части прямого чтения). Выход — байты ответа или 3072 float.
// Длина блока в сетевом порядке, числа слоя в порядке процессора x86-64.
static bool field(std::string & s) {
    unsigned char b[4];
    if (fread(b, 1, 4, stdin) != 4) return false;
    const unsigned n = (unsigned(b[0]) << 24) | (unsigned(b[1]) << 16) | (unsigned(b[2]) << 8) | b[3];
    if (!n || n > 32768) return false;
    s.resize(n);
    return fread(s.data(), 1, n, stdin) == n;
}

static bool send_block(const void * data, unsigned n) {
    const unsigned char b[] = { uint8_t(n >> 24), uint8_t(n >> 16), uint8_t(n >> 8), uint8_t(n) };
    return fwrite(b, 1, 4, stdout) == 4 && (!n || fwrite(data, 1, n, stdout) == n) && fflush(stdout) == 0;
}

static int replay(llama_context * ctx, const llama_vocab * vocab, state_read::Hook & hook, bool dialogue) {
    const int batch = (int) llama_n_batch(ctx);
    const auto stop = [] { return interrupted != 0; };
    std::signal(SIGINT, interrupt);
    for (;;) {
        int kind = getchar();
        if (kind == EOF) return ferror(stdin) ? 1 : 0;
        std::string first, second, tail;
        if (dialogue != (kind == 'D') || stop() || !field(first) || (!dialogue && !field(second))) return 1;
        if (kind == 'L') {
            if (!field(tail)) return 1;
            const auto parts = state_read::split(vocab, first, second, tail);
            if (!parts.ok) {
                if (!send_block(nullptr, 0)) return 1;
                continue;
            }
            const auto result = state_read::read_mean(ctx, hook, parts.head, parts.seg, 21, batch, stop);
            if (stop() || result.mean.size() != 3072 || !send_block(result.mean.data(), 3072 * 4)) return 1;
            continue;
        }
        if (!dialogue && kind != 'T') return 1;
        // В опыте с лентой несколько ходов уже обёрнуты в ChatML в том же порядке.
        const int limit = dialogue ? 32 : 2;
        // ChatTemplates.ALL_MESSAGES для одного системного и одного пользовательского сообщения.
        const std::string prompt = dialogue ? first : "<|im_start|>system\n" + first + "<|im_end|>\n<|im_start|>user\n" +
            second + "<|im_end|>\n<|im_start|>assistant\n";
        auto input = record_splice::tokenize(vocab, prompt, true);
        if (input.empty() || input.size() + limit > llama_n_ctx(ctx)) return 1;
        llama_memory_clear(llama_get_memory(ctx), true);
        for (size_t i = 0; i < input.size(); i += batch) {
            const int n = (int) std::min<size_t>(batch, input.size() - i);
            if (stop() || llama_decode(ctx, llama_batch_get_one(input.data() + i, n)) != 0) return 1;
        }
        std::string text;
        auto * greedy = llama_sampler_init_greedy();
        bool ok = true;
        for (int i = 0; i < limit; ++i) {
            llama_token id = llama_sampler_sample(greedy, ctx, -1);
            if (llama_vocab_is_eog(vocab, id)) break;
            char piece[1024];
            int n = llama_token_to_piece(vocab, id, piece, sizeof(piece), 0, false);
            if (n < 0) { ok = false; break; }
            text.append(piece, n);
            if (i + 1 < limit && (stop() || llama_decode(ctx, llama_batch_get_one(&id, 1)) != 0)) { ok = false; break; }
        }
        llama_sampler_free(greedy);
        if (!ok || stop() || !send_block(text.data(), text.size())) return 1;
    }
}

int main(int argc, char ** argv) {
    if (argc < 3 || (argc < 4 && std::string(argv[1]) != "sud" && std::string(argv[1]) != "dialogue")) { fprintf(stderr, "см. начало файла\n"); return 1; }
    std::string mode = argv[1];
    if (mode != "chitat" && mode != "skorost" && mode != "sud" && mode != "dialogue") { fprintf(stderr, "неизвестный режим\n"); return 1; }
    llama_backend_init();
    llama_model * m = llama_model_load_from_file(argv[2], llama_model_default_params());
    if (!m) { printf("модель не загрузилась\n"); return 1; }
    const llama_vocab * V = llama_model_get_vocab(m);
    static state_read::Hook hook;
    auto cp = llama_context_default_params();
    cp.n_ctx = 4096; cp.n_batch = 512; cp.n_ubatch = 256;
    int th = getenv("THREADS") ? atoi(getenv("THREADS")) : 2; cp.n_threads = th; cp.n_threads_batch = th;
    cp.type_k = GGML_TYPE_Q8_0; cp.type_v = GGML_TYPE_Q8_0; cp.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_ENABLED;
    bool with_cb = mode == "sud" || mode == "chitat" || (mode == "skorost" && atoi(argv[3]) != 0);
    if (with_cb) { cp.cb_eval = state_read::callback; cp.cb_eval_user_data = &hook; }
    llama_context * C = llama_init_from_model(m, cp);
    if (!C) { printf("контекст не создан\n"); return 1; }

    if (mode == "sud" || mode == "dialogue") {
        const int status = replay(C, V, hook, mode == "dialogue");
        llama_free(C);
        llama_model_free(m);
        llama_backend_free();
        return status;
    }
    if (mode == "chitat") {
        if (argc < 7) { fprintf(stderr, "chitat: мало аргументов\n"); return 1; }
        std::string wall = slurp(argv[3]); int layer = atoi(argv[5]);
        auto items = load_items(argv[4]);
        if (items.empty() || wall.empty()) { fprintf(stderr, "нет заданий или стены\n"); return 1; }
        FILE * out = fopen(argv[6], "wb");
        if (!out) { perror("выход"); return 1; }
        std::signal(SIGINT, interrupt);
        for (auto & it : items) {
            double t0 = now();
            state_read::Split s = state_read::split(V, wall, it.head, it.tail);
            if (!s.ok) { printf("%s: граница сдвинута\n", it.name.c_str()); return 1; }
            state_read::Result r = state_read::read_mean(C, hook, s.head, s.seg, layer, (int) cp.n_batch,
                                                         [] { return interrupted != 0; });
            if (r.mean.empty()) { printf("%s: не прочитано: %s\n", it.name.c_str(), r.why.c_str()); return 1; }
            if (fwrite(r.mean.data(), 4, r.mean.size(), out) != r.mean.size()) {
                perror("запись"); return 1;
            }
            printf("%s: начало %zu ток., отрезок %zu ток., %.2f с\n", it.name.c_str(), s.head.size(), s.seg.size(), now() - t0);
            fflush(stdout);
        }
        if (fclose(out) != 0) { perror("закрытие"); return 1; }
        return 0;
    }
    // skorost
    std::vector<llama_token> p(512);
    for (int i = 0; i < 512; i++) p[i] = (llama_token) (1000 + (i * 37) % 20000);
    double best_pp = 1e9, best_tg = 1e9;
    auto * smp = llama_sampler_init_greedy();
    for (int rep = 0; rep < 3; rep++) {
        llama_memory_clear(llama_get_memory(C), true);
        double t0 = now();
        for (int i = 0; i < 512; i += 512) llama_decode(C, llama_batch_get_one(p.data() + i, 512));
        double t1 = now();
        for (int g = 0; g < 64; g++) {
            llama_token id = llama_sampler_sample(smp, C, -1);
            llama_decode(C, llama_batch_get_one(&id, 1));
        }
        double t2 = now();
        best_pp = std::min(best_pp, t1 - t0); best_tg = std::min(best_tg, t2 - t1);
    }
    printf("вызов %s: обсчёт 512 ток. %.2f с (%.1f ток/с), печать 64 ток. %.2f с (%.2f ток/с)\n",
           with_cb ? "есть" : "нет", best_pp, 512 / best_pp, best_tg, 64 / best_tg);
    return 0;
}
