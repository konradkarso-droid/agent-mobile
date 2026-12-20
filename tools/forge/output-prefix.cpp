// CPU smoke test. Run with the pinned llama.cpp and a local tiny GGUF.
// Compares the same greedy trace with and without the hook. No Android or JNI.
#include "state_read/state_read.h"
#include <algorithm>
#include <cmath>
#include <iostream>
#include <stdexcept>

static void check(bool ok) {
    if (!ok) throw std::runtime_error("output prefix invariant");
}

struct Trace {
    std::vector<llama_token> ids;
    std::vector<float> mean;
};

static Trace run(llama_model * model, int count, bool observe) {
    state_read::Hook hook;
    auto params = llama_context_default_params();
    params.cb_eval = state_read::callback;
    params.cb_eval_user_data = &hook;
    params.n_ctx = 256;
    params.n_threads = params.n_threads_batch = 1;
    params.op_offload = false;
    auto * ctx = llama_init_from_model(model, params);
    check(ctx != nullptr);
    const auto * vocab = llama_model_get_vocab(model);
    std::vector<llama_token> prompt(64);
    const int n = llama_tokenize(vocab, "fun fold", 8, prompt.data(), 64, true, false);
    check(n > 0 && llama_decode(ctx, llama_batch_get_one(prompt.data(), n)) == 0);
    state_read::OutputPrefix prefix(hook);
    check(!prefix.start(model, llama_model_n_layer(model)-1, 16));
    if (observe) check(prefix.start(model, 2, 16));
    Trace out;
    for (int i=1; i<=count; ++i) {
        const float * logits = llama_get_logits_ith(ctx, -1);
        llama_token id = std::max_element(logits, logits + llama_vocab_n_tokens(vocab)) - logits;
        out.ids.push_back(id);
        check(llama_decode(ctx, llama_batch_get_one(&id, 1)) == 0);
        if (observe && i == 16) out.mean = prefix.finish(i).mean;
        if (i >= 16) check(hook.layer.load() == -1);
    }
    if (observe && count < 16) check(prefix.finish(count).mean.empty());
    check(hook.layer.load() == -1);
    llama_free(ctx);
    return out;
}

int main(int argc, char ** argv) {
    check(argc == 2);
    llama_backend_init();
    auto params = llama_model_default_params();
    params.n_gpu_layers = 0;
    auto * model = llama_model_load_from_file(argv[1], params);
    check(model != nullptr);
    const auto regular = run(model, 32, false);
    const auto observed = run(model, 32, true);
    check(regular.ids == observed.ids);
    check(observed.mean.size() == (size_t) llama_model_n_embd(model));
    check(std::all_of(observed.mean.begin(), observed.mean.end(), [](float f){ return std::isfinite(f); }));
    check(std::any_of(observed.mean.begin(), observed.mean.end(), [](float f){ return f != 0; }));
    check(run(model, 16, true).mean == observed.mean);
    check(run(model, 15, true).mean.empty());
    std::cout << "greedy IDs 32/32, width " << observed.mean.size()
              << ", same first 16, short window refused\n";
    llama_model_free(model);
    llama_backend_free();
}
