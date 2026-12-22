// Our small JNI layer over llama.cpp. The official Android binding has no state save/restore
// (and later no grammar or embeddings), so we talk to the C API directly. Every call for a session
// must come from one thread: LlamaEngine.kt runs them all on its own.

#include <android/log.h>
#include <jni.h>

#include <sys/mman.h>

#include <algorithm>
#include <cstdio>
#include <fstream>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

#include "chat.h"
#include "common.h"
#include "ggml-backend.h"
#include "gguf.h"
#include "llama.h"

#define TAG "CompanionLlama"

namespace {

std::mutex g_error_mutex;
std::string g_last_error;

void log_callback(ggml_log_level level, const char *text, void * /*user_data*/) {
    if (level == GGML_LOG_LEVEL_ERROR) {
        std::lock_guard<std::mutex> lock(g_error_mutex);
        g_last_error = text;
        __android_log_write(ANDROID_LOG_ERROR, TAG, text);
    } else if (level == GGML_LOG_LEVEL_WARN) {
        __android_log_write(ANDROID_LOG_WARN, TAG, text);
    }
}

std::string last_error() {
    std::lock_guard<std::mutex> lock(g_error_mutex);
    return g_last_error;
}

void throw_error(JNIEnv *env, const std::string &message) {
    // Only plain characters: a file name in the message can hold any, and ThrowNew wants JNI's own kind of UTF-8.
    std::string plain = message;
    std::replace_if(plain.begin(), plain.end(), [](unsigned char c) { return c >= 0x80; }, '?');
    env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), plain.c_str());
}

struct Session {
    llama_model *model = nullptr;
    llama_context *ctx = nullptr;
    const llama_vocab *vocab = nullptr;
    llama_sampler *sampler = nullptr;
    std::vector<llama_token> decoded;    // what the model has in memory, in order
    std::vector<llama_token> to_read;    // prompt tokens not read yet
    size_t read_pos = 0;
    llama_token sampled = LLAMA_TOKEN_NULL;  // handed out but not fed back to the model yet
    std::string partial_utf8;            // a token can end in the middle of a character
    common_chat_templates_ptr templates;
    std::unique_ptr<common_chat_session> chat;  // set only for a turn that uses the model's own chat template
    std::string generated;                      // a chat-template turn's reply so far, to spot its stop strings
};

std::string json_escape(const std::string &text) {
    std::string out;
    out.reserve(text.size() + 2);
    for (unsigned char c : text) {
        switch (c) {
            case '"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default:
                if (c < 0x20) {
                    char buffer[8];
                    snprintf(buffer, sizeof(buffer), "\\u%04x", c);
                    out += buffer;
                } else {
                    out += static_cast<char>(c);
                }
        }
    }
    return out;
}

std::string json_string(const std::string &text) { return "\"" + json_escape(text) + "\""; }

Session *from_handle(jlong handle) { return reinterpret_cast<Session *>(handle); }

void append_utf8(std::string &out, uint32_t c) {
    if (c < 0x80) {
        out += static_cast<char>(c);
    } else if (c < 0x800) {
        out += static_cast<char>(0xC0 | (c >> 6));
        out += static_cast<char>(0x80 | (c & 0x3F));
    } else if (c < 0x10000) {
        out += static_cast<char>(0xE0 | (c >> 12));
        out += static_cast<char>(0x80 | ((c >> 6) & 0x3F));
        out += static_cast<char>(0x80 | (c & 0x3F));
    } else {
        out += static_cast<char>(0xF0 | (c >> 18));
        out += static_cast<char>(0x80 | ((c >> 12) & 0x3F));
        out += static_cast<char>(0x80 | ((c >> 6) & 0x3F));
        out += static_cast<char>(0x80 | (c & 0x3F));
    }
}

// Real UTF-8, not JNI's own kind (GetStringUTFChars), which writes an emoji as two broken halves: the tokenizer read
// those as junk, and the JSON parser refused the whole chat.
std::string to_string(JNIEnv *env, jstring text) {
    const jsize length = env->GetStringLength(text);
    std::vector<jchar> units(length);
    env->GetStringRegion(text, 0, length, units.data());
    std::string out;
    out.reserve(length);
    for (jsize i = 0; i < length; i++) {
        uint32_t c = units[i];
        if (c >= 0xD800 && c < 0xDC00 && i + 1 < length && units[i + 1] >= 0xDC00 && units[i + 1] < 0xE000) {
            c = 0x10000 + ((c - 0xD800) << 10) + (units[++i] - 0xDC00);
        } else if (c >= 0xD800 && c < 0xE000) {
            c = 0xFFFD;
        }
        append_utf8(out, c);
    }
    return out;
}

// The other way round: NewStringUTF can crash on bytes that aren't its own kind of UTF-8, and a model can write any bytes.
jstring to_jstring(JNIEnv *env, const std::string &text) {
    std::vector<jchar> units;
    units.reserve(text.size());
    for (size_t i = 0; i < text.size();) {
        const auto lead = static_cast<unsigned char>(text[i]);
        const size_t size = lead < 0x80 ? 1 : lead >= 0xF0 && lead < 0xF5 ? 4 : lead >= 0xE0 && lead < 0xF0 ? 3 : lead >= 0xC2 && lead < 0xE0 ? 2 : 0;
        uint32_t c = size == 1 ? lead : size == 2 ? lead & 0x1F : size == 3 ? lead & 0x0F : lead & 0x07;
        bool whole = size > 0 && i + size <= text.size();
        for (size_t k = 1; whole && k < size; k++) {
            const auto next = static_cast<unsigned char>(text[i + k]);
            whole = (next & 0xC0) == 0x80;
            c = (c << 6) | (next & 0x3F);
        }
        if (!whole || c > 0x10FFFF || (c >= 0xD800 && c < 0xE000)) {
            units.push_back(0xFFFD);
            i++;
            continue;
        }
        if (c >= 0x10000) {
            units.push_back(static_cast<jchar>(0xD800 + ((c - 0x10000) >> 10)));
            units.push_back(static_cast<jchar>(0xDC00 + ((c - 0x10000) & 0x3FF)));
        } else {
            units.push_back(static_cast<jchar>(c));
        }
        i += size;
    }
    return env->NewString(units.data(), static_cast<jsize>(units.size()));
}

std::vector<llama_token> tokenize_part(const llama_vocab *vocab, const std::string &text, bool parse_special) {
    if (text.empty()) return {};
    int32_t needed = -llama_tokenize(vocab, text.c_str(), static_cast<int32_t>(text.size()), nullptr, 0, false, parse_special);
    std::vector<llama_token> tokens(needed);
    llama_tokenize(vocab, text.c_str(), static_cast<int32_t>(text.size()), tokens.data(), needed, false, parse_special);
    return tokens;
}

// The prompt carries <bos> and turn markers as text, so special tokens are parsed and none added, except inside
// U+E000 ... U+E001 (GemmaPrompt.asText): text that came from the user, a tool or another app is read as plain text,
// so it can't fake a control token. The marks themselves are dropped; they can nest.
std::vector<llama_token> tokenize(const llama_vocab *vocab, const std::string &text) {
    static const std::string kStart = "\xEE\x80\x80";
    static const std::string kEnd = "\xEE\x80\x81";
    std::vector<llama_token> tokens;
    std::string part;
    int depth = 0;
    auto flush = [&]() {
        auto more = tokenize_part(vocab, part, depth == 0);
        tokens.insert(tokens.end(), more.begin(), more.end());
        part.clear();
    };
    for (size_t i = 0; i < text.size();) {
        if (text.compare(i, kStart.size(), kStart) == 0) {
            flush();
            depth++;
            i += kStart.size();
        } else if (text.compare(i, kEnd.size(), kEnd) == 0) {
            flush();
            if (depth > 0) depth--;
            i += kEnd.size();
        } else {
            part += text[i++];
        }
    }
    flush();
    return tokens;
}

// Length of the part of s that doesn't end in an unfinished character.
size_t complete_utf8_length(const std::string &s) {
    size_t n = s.size();
    for (size_t back = 1; back <= 3 && back <= n; back++) {
        auto c = static_cast<unsigned char>(s[n - back]);
        if ((c & 0xC0) == 0x80) continue;  // continuation byte, keep looking for the lead byte
        size_t needed = c >= 0xF0 ? 4 : c >= 0xE0 ? 3 : c >= 0xC0 ? 2 : 1;
        return needed > back ? n - back : n;
    }
    return n;
}

// Clears the model's memory after a failed read, so the next turn starts from a known state.
void reset_memory(Session *s) {
    llama_memory_clear(llama_get_memory(s->ctx), true);
    s->decoded.clear();
    s->to_read.clear();
    s->read_pos = 0;
    s->sampled = LLAMA_TOKEN_NULL;
}

// Keeps whatever start of `tokens` the model already has in memory and queues the rest to be read.
// Returns how many were kept, or -1 after throwing.
jint begin_tokens(JNIEnv *env, Session *s, const std::vector<llama_token> &tokens, jfloat temperature, jint topK,
                  jfloat topP, jint seed) {
    if (tokens.empty() || tokens.size() >= llama_n_ctx(s->ctx)) {
        throw_error(env, "Prompt has " + std::to_string(tokens.size()) + " tokens, the model's memory holds " +
                             std::to_string(llama_n_ctx(s->ctx)));
        return -1;
    }

    size_t reused = 0;
    while (reused < tokens.size() && reused < s->decoded.size() && tokens[reused] == s->decoded[reused]) reused++;
    if (reused == tokens.size()) reused--;  // at least one token must be read to get a fresh next-word guess

    if (!llama_memory_seq_rm(llama_get_memory(s->ctx), 0, static_cast<llama_pos>(reused), -1)) {
        reset_memory(s);
        reused = 0;
    }
    s->decoded.resize(reused);
    s->to_read.assign(tokens.begin() + static_cast<long>(reused), tokens.end());
    s->read_pos = 0;
    s->sampled = LLAMA_TOKEN_NULL;
    s->partial_utf8.clear();
    s->generated.clear();

    if (s->sampler) llama_sampler_free(s->sampler);
    s->sampler = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(s->sampler, llama_sampler_init_top_k(topK));
    llama_sampler_chain_add(s->sampler, llama_sampler_init_top_p(topP, 1));
    llama_sampler_chain_add(s->sampler, llama_sampler_init_temp(temperature));
    llama_sampler_chain_add(s->sampler, llama_sampler_init_dist(static_cast<uint32_t>(seed)));
    return static_cast<jint>(reused);
}

std::string message_json(const common_chat_msg &msg, bool finished) {
    // While it's being written, the text can stop in the middle of a character: that one comes with the next token.
    const std::string content = finished ? msg.content : msg.content.substr(0, complete_utf8_length(msg.content));
    std::string calls;
    for (const auto &call : msg.tool_calls) {
        if (!calls.empty()) calls += ",";
        calls += "{\"name\":" + json_string(call.name) + ",\"arguments\":" + json_string(call.arguments) + "}";
    }
    return "{\"content\":" + json_string(content) + ",\"reasoning\":" + json_string(msg.reasoning_content) +
           ",\"tool_calls\":[" + calls + "]}";
}

}  // namespace

extern "C" {

JNIEXPORT void JNICALL
Java_io_github_rdilipkumar_companion_llm_LlamaNative_initBackend(JNIEnv *env, jobject, jstring nativeLibDir) {
    llama_log_set(log_callback, nullptr);
    ggml_backend_load_all_from_path(to_string(env, nativeLibDir).c_str());
    llama_backend_init();
}

#ifndef MADV_PAGEOUT
#define MADV_PAGEOUT 21
#endif

// HyperOS stops an app whose PSS passes 6 GB. The model file's cached pages count, though they can be read
// again any time, so drop them from this process. Returns the bytes of mapping advised.
JNIEXPORT jlong JNICALL
Java_io_github_rdilipkumar_companion_llm_LlamaNative_trimMappedFile(JNIEnv *env, jobject, jstring path) {
    const std::string file = to_string(env, path);
    std::ifstream maps("/proc/self/maps");
    std::string line;
    jlong advised = 0;
    while (std::getline(maps, line)) {
        if (line.size() < file.size() || line.compare(line.size() - file.size(), file.size(), file) != 0) continue;
        unsigned long start = 0, end = 0;
        if (std::sscanf(line.c_str(), "%lx-%lx", &start, &end) != 2) continue;
        if (madvise(reinterpret_cast<void *>(start), end - start, MADV_PAGEOUT) == 0) advised += static_cast<jlong>(end - start);
    }
    return advised;
}

JNIEXPORT jstring JNICALL
Java_io_github_rdilipkumar_companion_llm_LlamaNative_systemInfo(JNIEnv *env, jobject) {
    return to_jstring(env, llama_print_system_info());
}

JNIEXPORT jlong JNICALL
Java_io_github_rdilipkumar_companion_llm_LlamaNative_loadModel(JNIEnv *env, jobject, jstring path, jint contextTokens,
                                                               jint threads, jint promptThreads, jint batchTokens) {
    std::string model_path = to_string(env, path);
    llama_model *model = llama_model_load_from_file(model_path.c_str(), llama_model_default_params());
    if (!model) {
        throw_error(env, "Could not load " + model_path + ": " + last_error());
        return 0;
    }

    llama_context_params params = llama_context_default_params();
    params.n_ctx = contextTokens;
    params.n_batch = batchTokens;
    params.n_ubatch = batchTokens;
    params.n_threads = threads;
    params.n_threads_batch = promptThreads;
    params.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_ENABLED;
    llama_context *ctx = llama_init_from_model(model, params);
    if (!ctx) {
        llama_model_free(model);
        throw_error(env, "Could not start " + model_path + ": " + last_error());
        return 0;
    }

    auto *session = new Session();
    session->model = model;
    session->ctx = ctx;
    session->vocab = llama_model_get_vocab(model);
    return reinterpret_cast<jlong>(session);
}

JNIEXPORT void JNICALL
Java_io_github_rdilipkumar_companion_llm_LlamaNative_setThreads(JNIEnv *, jobject, jlong handle, jint threads, jint promptThreads) {
    llama_set_n_threads(from_handle(handle)->ctx, threads, promptThreads);
}

JNIEXPORT void JNICALL
Java_io_github_rdilipkumar_companion_llm_LlamaNative_freeModel(JNIEnv *, jobject, jlong handle) {
    Session *s = from_handle(handle);
    s->chat.reset();
    s->templates.reset();
    if (s->sampler) llama_sampler_free(s->sampler);
    llama_free(s->ctx);
    llama_model_free(s->model);
    delete s;
}

JNIEXPORT jint JNICALL
Java_io_github_rdilipkumar_companion_llm_LlamaNative_countTokens(JNIEnv *env, jobject, jlong handle, jstring text) {
    return static_cast<jint>(tokenize(from_handle(handle)->vocab, to_string(env, text)).size());
}

// Sets up a turn and returns how many prompt tokens are already in the model's memory: only the
// rest has to be read, which is what makes later turns fast.
JNIEXPORT jint JNICALL
Java_io_github_rdilipkumar_companion_llm_LlamaNative_beginTurn(JNIEnv *env, jobject, jlong handle, jstring prompt,
                                                               jfloat temperature, jint topK, jfloat topP, jint seed) {
    Session *s = from_handle(handle);
    s->chat.reset();
    std::vector<llama_token> tokens = tokenize(s->vocab, to_string(env, prompt));
    jint reused = begin_tokens(env, s, tokens, temperature, topK, topP, seed);
    return reused < 0 ? 0 : reused;
}

// Builds the prompt with the model's own chat template (messages and tools in OpenAI's JSON format)
// and sets up a turn like beginTurn. The reply is then parsed as it's written; see chatMessage.
JNIEXPORT jstring JNICALL
Java_io_github_rdilipkumar_companion_llm_LlamaNative_chatBegin(JNIEnv *env, jobject, jlong handle, jstring messagesJson,
                                                               jstring toolsJson, jfloat temperature, jint topK,
                                                               jfloat topP, jint seed) {
    Session *s = from_handle(handle);
    std::vector<llama_token> tokens;
    try {
        if (!s->templates) s->templates = common_chat_templates_init(s->model, "");
        common_chat_templates_inputs inputs;
        inputs.messages = common_chat_msgs_parse_oaicompat(common_json::parse(to_string(env, messagesJson)));
        inputs.tools = common_chat_tools_parse_oaicompat(common_json::parse(to_string(env, toolsJson)));
        inputs.tool_choice = inputs.tools.empty() ? COMMON_CHAT_TOOL_CHOICE_NONE : COMMON_CHAT_TOOL_CHOICE_AUTO;
        inputs.parallel_tool_calls = false;
        inputs.add_generation_prompt = true;
        inputs.use_jinja = true;
        inputs.enable_thinking = false;
        inputs.add_bos = llama_vocab_get_add_bos(s->vocab);
        s->chat = std::make_unique<common_chat_session>(s->templates.get(), s->vocab, inputs);

        bool first = true;
        for (const auto &part : s->chat->prompt().parts) {
            // Text the user typed is read as plain text, so it can't fake the template's control tokens.
            auto partTokens = common_tokenize(s->vocab, part.text, first && inputs.add_bos, !part.is_input);
            tokens.insert(tokens.end(), partTokens.begin(), partTokens.end());
            first = false;
        }
    } catch (const std::exception &e) {
        s->chat.reset();
        throw_error(env, std::string("This model's chat template couldn't be used: ") + e.what());
        return nullptr;
    }

    jint reused = begin_tokens(env, s, tokens, temperature, topK, topP, seed);
    if (reused < 0) return nullptr;

    std::string stops;
    for (const auto &stop : s->chat->additional_stops()) stops += (stops.empty() ? "" : ",") + json_string(stop);
    std::string info = "{\"format\":" + json_string(common_chat_format_name(s->chat->format())) +
                       ",\"prompt_tokens\":" + std::to_string(tokens.size()) + ",\"reused\":" + std::to_string(reused) +
                       ",\"stops\":[" + stops + "]}";
    return to_jstring(env, info);
}

// The chat-template turn's reply as parsed so far (or for good, with finish), as JSON:
// {"content", "reasoning", "tool_calls": [{"name", "arguments"}]}.
JNIEXPORT jstring JNICALL
Java_io_github_rdilipkumar_companion_llm_LlamaNative_chatMessage(JNIEnv *env, jobject, jlong handle, jboolean finish) {
    Session *s = from_handle(handle);
    if (!s->chat) {
        throw_error(env, "No chat-template turn is running");
        return nullptr;
    }
    try {
        const common_chat_msg &msg = finish ? s->chat->finish() : s->chat->msg();
        std::string json = message_json(msg, finish);
        if (finish) s->chat.reset();
        return to_jstring(env, json);
    } catch (const std::exception &e) {
        s->chat.reset();
        throw_error(env, std::string("The model's reply couldn't be read: ") + e.what());
        return nullptr;
    }
}

// Facts from a GGUF file's header, without loading the model: architecture, name, size label,
// context length and whether it carries its own chat template.
JNIEXPORT jstring JNICALL
Java_io_github_rdilipkumar_companion_llm_LlamaNative_ggufInfo(JNIEnv *env, jobject, jstring path) {
    std::string file = to_string(env, path);
    gguf_init_params params = {true, nullptr};
    gguf_context *g = gguf_init_from_file(file.c_str(), params);
    if (!g) {
        throw_error(env, "Not a readable GGUF file: " + file);
        return nullptr;
    }
    auto text = [&](const std::string &key) -> std::string {
        int64_t id = gguf_find_key(g, key.c_str());
        return id >= 0 && gguf_get_kv_type(g, id) == GGUF_TYPE_STRING ? gguf_get_val_str(g, id) : "";
    };
    auto whole = [&](const std::string &key) -> long long {
        int64_t id = gguf_find_key(g, key.c_str());
        if (id < 0) return -1;
        switch (gguf_get_kv_type(g, id)) {
            case GGUF_TYPE_UINT32: return gguf_get_val_u32(g, id);
            case GGUF_TYPE_UINT64: return static_cast<long long>(gguf_get_val_u64(g, id));
            case GGUF_TYPE_INT32: return gguf_get_val_i32(g, id);
            default: return -1;
        }
    };
    std::string arch = text("general.architecture");
    std::string info = "{\"architecture\":" + json_string(arch) + ",\"name\":" + json_string(text("general.name")) +
                       ",\"size_label\":" + json_string(text("general.size_label")) +
                       ",\"context_length\":" + std::to_string(whole(arch + ".context_length")) +
                       ",\"has_chat_template\":" + (gguf_find_key(g, "tokenizer.chat_template") >= 0 ? "true" : "false") +
                       "}";
    gguf_free(g);
    return to_jstring(env, info);
}

// Reads one batch of the prompt and returns how many tokens are left. Reading in steps lets a
// stop take effect between batches.
JNIEXPORT jint JNICALL
Java_io_github_rdilipkumar_companion_llm_LlamaNative_readPrompt(JNIEnv *env, jobject, jlong handle) {
    Session *s = from_handle(handle);
    auto count = std::min<size_t>(llama_n_batch(s->ctx), s->to_read.size() - s->read_pos);
    llama_token *first = s->to_read.data() + s->read_pos;
    int32_t result = llama_decode(s->ctx, llama_batch_get_one(first, static_cast<int32_t>(count)));
    if (result != 0) {
        reset_memory(s);
        throw_error(env, "Reading the prompt failed (code " + std::to_string(result) + "): " + last_error());
        return 0;
    }
    s->decoded.insert(s->decoded.end(), first, first + count);
    s->read_pos += count;
    return static_cast<jint>(s->to_read.size() - s->read_pos);
}

// Returns the next bit of text (empty if a character isn't finished yet), or null at the end of the
// reply. Bytes, not a String: JNI's NewStringUTF can't take emoji.
JNIEXPORT jbyteArray JNICALL
Java_io_github_rdilipkumar_companion_llm_LlamaNative_nextPiece(JNIEnv *env, jobject, jlong handle) {
    Session *s = from_handle(handle);
    if (s->sampled != LLAMA_TOKEN_NULL) {
        if (s->decoded.size() + 1 >= llama_n_ctx(s->ctx)) return nullptr;  // memory full, end the reply
        int32_t result = llama_decode(s->ctx, llama_batch_get_one(&s->sampled, 1));
        if (result != 0) {
            reset_memory(s);
            throw_error(env, "Writing failed (code " + std::to_string(result) + "): " + last_error());
            return nullptr;
        }
        s->decoded.push_back(s->sampled);
    }

    llama_token token = llama_sampler_sample(s->sampler, s->ctx, -1);
    if (llama_vocab_is_eog(s->vocab, token)) {
        s->sampled = LLAMA_TOKEN_NULL;
        return nullptr;
    }
    s->sampled = token;

    char buffer[256];
    int32_t length = llama_token_to_piece(s->vocab, token, buffer, sizeof(buffer), 0, true);
    if (length < 0) {
        throw_error(env, "A token was too long to read: " + std::to_string(token));
        return nullptr;
    }
    s->partial_utf8.append(buffer, length);

    if (s->chat) {
        std::string piece(buffer, length);
        common_chat_input chunk;
        chunk.append(piece, token);
        try {
            s->chat->feed(chunk);
        } catch (const std::exception &e) {
            __android_log_print(ANDROID_LOG_WARN, TAG, "Reply parse error so far: %s", e.what());
        }
        s->generated += piece;
        for (const auto &stop : s->chat->additional_stops()) {
            if (!stop.empty() && s->generated.size() >= stop.size() &&
                s->generated.compare(s->generated.size() - stop.size(), stop.size(), stop) == 0) {
                s->sampled = LLAMA_TOKEN_NULL;
                return nullptr;
            }
        }
    }

    size_t complete = complete_utf8_length(s->partial_utf8);
    jbyteArray out = env->NewByteArray(static_cast<jsize>(complete));
    env->SetByteArrayRegion(out, 0, static_cast<jsize>(complete),
                            reinterpret_cast<const jbyte *>(s->partial_utf8.data()));
    s->partial_utf8.erase(0, complete);
    return out;
}

// Saves what the model has in memory, so a later app start can skip reading the same text again.
JNIEXPORT void JNICALL
Java_io_github_rdilipkumar_companion_llm_LlamaNative_saveState(JNIEnv *env, jobject, jlong handle, jstring path) {
    Session *s = from_handle(handle);
    size_t written = llama_state_seq_save_file(s->ctx, to_string(env, path).c_str(), 0, s->decoded.data(), s->decoded.size());
    if (written == 0) throw_error(env, "Could not save the model's memory: " + last_error());
}

// Returns false if the file can't be used; the caller then reads the text the normal way.
JNIEXPORT jboolean JNICALL
Java_io_github_rdilipkumar_companion_llm_LlamaNative_loadState(JNIEnv *env, jobject, jlong handle, jstring path) {
    Session *s = from_handle(handle);
    std::vector<llama_token> tokens(llama_n_ctx(s->ctx));
    size_t count = 0;
    size_t read = llama_state_seq_load_file(s->ctx, to_string(env, path).c_str(), 0, tokens.data(), tokens.size(), &count);
    if (read == 0) {
        reset_memory(s);
        return JNI_FALSE;
    }
    tokens.resize(count);
    s->decoded = std::move(tokens);
    return JNI_TRUE;
}

}  // extern "C"
