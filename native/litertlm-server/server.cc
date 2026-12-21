#include <algorithm>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <csignal>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <dlfcn.h>
#include <fcntl.h>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <mutex>
#include <queue>
#include <sstream>
#include <string>
#include <thread>
#include <unistd.h>
#include <vector>

#include "conversation.h"
#include "engine.h"
#include "error_reporter.h"
#include "httplib.h"
#include "nlohmann/json.hpp"

namespace fs = std::filesystem;
using json = nlohmann::json;

namespace {

struct Options {
  std::string model;
  std::string npu_model;
  std::string alias = "local";
  std::string host = "127.0.0.1";
  int port = 8091;
  std::string backends = "npu,gpu,cpu";
  int max_tokens = 4096;
  int threads = 4;
  std::string cache_dir;
  std::string dispatch_dir;
  std::string state_dir;
  int idle_seconds = 600;
  bool probe_backends = false;
  std::string soc;
  std::string bench_backend;
};

std::string env_str(const char* name) {
  const char* v = std::getenv(name);
  return v ? std::string(v) : std::string();
}

std::string last_error() {
  const char* msg = litert_lm_get_last_error_message();
  return msg ? std::string(msg) : std::string("unknown error");
}

std::vector<std::string> split_csv(const std::string& s) {
  std::vector<std::string> out;
  std::stringstream ss(s);
  std::string item;
  while (std::getline(ss, item, ',')) {
    item.erase(0, item.find_first_not_of(" \t\r\n"));
    auto last = item.find_last_not_of(" \t\r\n");
    if (last != std::string::npos) item.erase(last + 1);
    else item.clear();
    if (!item.empty()) out.push_back(item);
  }
  return out;
}

bool constant_time_equal(const std::string& a, const std::string& b) {
  if (a.size() != b.size()) return false;
  unsigned char diff = 0;
  for (size_t i = 0; i < a.size(); ++i) {
    diff |= static_cast<unsigned char>(a[i]) ^ static_cast<unsigned char>(b[i]);
  }
  return diff == 0;
}

std::string read_file_trimmed(const fs::path& p) {
  std::ifstream f(p);
  if (!f) return "";
  std::string s((std::istreambuf_iterator<char>(f)), std::istreambuf_iterator<char>());
  auto first = s.find_first_not_of(" \t\r\n");
  if (first == std::string::npos) return "";
  auto last = s.find_last_not_of(" \t\r\n");
  return s.substr(first, last - first + 1);
}

void write_file_sync(const fs::path& p, const std::string& content) {
  std::error_code ec;
  if (p.has_parent_path()) fs::create_directories(p.parent_path(), ec);
  int fd = ::open(p.c_str(), O_WRONLY | O_CREAT | O_TRUNC, 0600);
  if (fd < 0) return;
  const char* data = content.data();
  size_t remaining = content.size();
  while (remaining > 0) {
    ssize_t n = ::write(fd, data, remaining);
    if (n <= 0) break;
    data += n;
    remaining -= static_cast<size_t>(n);
  }
  ::fsync(fd);
  ::close(fd);
}

std::vector<std::string> read_failed(const fs::path& state_dir) {
  std::vector<std::string> failed;
  if (state_dir.empty()) return failed;
  std::ifstream f(state_dir / "failed.txt");
  std::string line;
  while (std::getline(f, line)) {
    auto first = line.find_first_not_of(" \t\r\n");
    if (first == std::string::npos) continue;
    auto last = line.find_last_not_of(" \t\r\n");
    auto name = line.substr(first, last - first + 1);
    if (std::find(failed.begin(), failed.end(), name) == failed.end()) {
      failed.push_back(name);
    }
  }
  return failed;
}

void append_failed(const fs::path& state_dir, const std::string& backend) {
  if (state_dir.empty() || backend.empty()) return;
  auto failed = read_failed(state_dir);
  if (std::find(failed.begin(), failed.end(), backend) != failed.end()) return;
  failed.push_back(backend);
  std::string out;
  for (const auto& b : failed) out += b + "\n";
  write_file_sync(state_dir / "failed.txt", out);
}

bool contains(const std::vector<std::string>& v, const std::string& s) {
  return std::find(v.begin(), v.end(), s) != v.end();
}

std::string npu_vendor_for_soc(const std::string& soc) {
  if (soc.empty()) return "";
  std::string upper = soc;
  std::transform(upper.begin(), upper.end(), upper.begin(), [](unsigned char c) {
    return static_cast<char>(std::toupper(c));
  });
  if (upper.rfind("SM", 0) == 0 || upper.rfind("QCS", 0) == 0) return "qualcomm";
  if (upper.rfind("MT", 0) == 0) return "mediatek";
  if (upper.find("TENSOR") != std::string::npos) return "google_tensor";
  return "";
}

std::string dispatch_lib_for_vendor(const std::string& vendor) {
  if (vendor == "qualcomm") return "libLiteRtDispatch_Qualcomm.so";
  if (vendor == "mediatek") return "libLiteRtDispatch_MediaTek.so";
  if (vendor == "google_tensor") return "libLiteRtDispatch_GoogleTensor.so";
  return "";
}

bool try_dlopen(const std::string& lib_name, std::string& err_out) {
  ::dlerror();
  void* h = ::dlopen(lib_name.c_str(), RTLD_NOW | RTLD_LOCAL);
  if (!h) {
    const char* e = ::dlerror();
    err_out = e ? std::string(e) : (lib_name + " failed to load");
    return false;
  }
  ::dlclose(h);
  return true;
}

int run_probe(const Options& opt) {
  bool npu = false;
  std::string npu_reason;
  bool gpu = false;
  std::string gpu_reason;

  // Probe NPU dispatch library (and Qualcomm QNN runtime if Qualcomm SoC).
  std::string vendor = npu_vendor_for_soc(opt.soc);
  if (vendor.empty()) {
    npu_reason = opt.soc.empty() ? "SoC model unknown" : ("No NPU dispatch library for " + opt.soc);
  } else {
    std::string lib_name = dispatch_lib_for_vendor(vendor);
    fs::path lib_path = opt.dispatch_dir.empty() ? fs::path(lib_name) : (fs::path(opt.dispatch_dir) / lib_name);
    std::error_code ec;
    if (!fs::is_regular_file(lib_path, ec)) {
      npu_reason = "Missing " + lib_name;
    } else {
      std::string err;
      if (!try_dlopen(lib_path.string(), err)) {
        npu_reason = "Cannot load " + lib_name + ": " + err;
      } else if (vendor == "qualcomm") {
        std::string qnn_err;
        if (try_dlopen("libQnnHtp.so", qnn_err)) {
          npu = true;
          npu_reason = "Qualcomm NPU runtime available";
        } else {
          npu_reason = "Qualcomm QNN library (libQnnHtp.so) not present on this device";
        }
      } else {
        npu = true;
        npu_reason = vendor + " dispatch library available";
      }
    }
  }

  // Probe GPU libraries (OpenCL preferred; Vulkan as secondary indicator).
  std::string gpu_err;
  if (try_dlopen("libOpenCL.so", gpu_err)) {
    gpu = true;
    gpu_reason = "OpenCL available";
  } else if (try_dlopen("libOpenCL-pixel.so", gpu_err)) {
    gpu = true;
    gpu_reason = "Pixel OpenCL available";
  } else if (try_dlopen("libvulkan.so", gpu_err)) {
    gpu = true;
    gpu_reason = "Vulkan available";
  } else {
    gpu_reason = "No OpenCL or Vulkan library found: " + gpu_err;
  }

  json out = {
      {"npu", npu},
      {"npuReason", npu_reason},
      {"gpu", gpu},
      {"gpuReason", gpu_reason},
  };
  std::cout << out.dump() << std::endl;
  return 0;
}

LiteRtLmEngine* create_engine(const Options& opt, const std::string& backend,
                              const std::string& model_path, bool enable_benchmark,
                              std::string& err_out) {
  litert_lm_clear_last_error();
  LiteRtLmEngineSettings* settings = nullptr;
  auto st = litert_lm_engine_settings_create(
      model_path.c_str(), backend.c_str(), nullptr, nullptr, &settings);
  if (st != kLiteRtLmStatusOk || !settings) {
    err_out = "settings_create failed: " + last_error();
    return nullptr;
  }
  if (opt.max_tokens > 0) {
    litert_lm_engine_settings_set_max_num_tokens(settings, opt.max_tokens);
  }
  if (!opt.cache_dir.empty()) {
    std::error_code ec;
    fs::create_directories(opt.cache_dir, ec);
    litert_lm_engine_settings_set_cache_dir(settings, opt.cache_dir.c_str());
  }
  if (backend == "cpu" && opt.threads > 0) {
    litert_lm_engine_settings_set_num_threads(settings, opt.threads);
  }
  if (backend == "npu" && !opt.dispatch_dir.empty()) {
    litert_lm_engine_settings_set_litert_dispatch_lib_dir(settings, opt.dispatch_dir.c_str());
  }
  if (enable_benchmark) {
    litert_lm_engine_settings_enable_benchmark(settings);
    litert_lm_engine_settings_set_num_prefill_tokens(settings, 128);
    litert_lm_engine_settings_set_num_decode_tokens(settings, 48);
  }

  LiteRtLmEngine* engine = nullptr;
  st = litert_lm_engine_create(settings, &engine);
  litert_lm_engine_settings_delete(settings);
  if (st != kLiteRtLmStatusOk || !engine) {
    err_out = "engine_create(" + backend + ") failed: " + last_error();
    return nullptr;
  }
  return engine;
}

int run_bench(const Options& opt) {
  const std::string& backend = opt.bench_backend;
  const std::string model_path = (backend == "npu" && !opt.npu_model.empty()) ? opt.npu_model : opt.model;
  if (model_path.empty()) {
    std::cerr << "benchmark: missing --model" << std::endl;
    return 2;
  }
  std::string err;
  LiteRtLmEngine* engine = create_engine(opt, backend, model_path, /*enable_benchmark=*/true, err);
  if (!engine) {
    std::cerr << err << std::endl;
    return 1;
  }

  LiteRtLmSessionConfig* sc = nullptr;
  litert_lm_session_config_create(&sc);
  if (sc) litert_lm_session_config_set_max_output_tokens(sc, 48);

  LiteRtLmSession* session = nullptr;
  auto st = litert_lm_engine_create_session(engine, sc, &session);
  if (sc) litert_lm_session_config_delete(sc);
  if (st != kLiteRtLmStatusOk || !session) {
    std::cerr << "create_session failed: " << last_error() << std::endl;
    litert_lm_engine_delete(engine);
    return 1;
  }

  // Feed a ~128-token prompt for prefill/decode measurement.
  const std::string prompt =
      "Write a concise technical explanation of how on-device language models "
      "manage memory, quantization, and compute scheduling across mobile CPU, "
      "GPU, and NPU accelerators. Include a brief comparison of latency and "
      "energy efficiency between integer and floating point inference.";
  LiteRtLmInputData* input = nullptr;
  st = litert_lm_input_data_create(kLiteRtLmInputDataTypeText, prompt.data(), prompt.size(), &input);
  if (st != kLiteRtLmStatusOk || !input) {
    std::cerr << "input_data_create failed: " << last_error() << std::endl;
    litert_lm_session_delete(session);
    litert_lm_engine_delete(engine);
    return 1;
  }

  const LiteRtLmInputData* inputs[] = {input};
  LiteRtLmResponses* responses = nullptr;
  auto t0 = std::chrono::steady_clock::now();
  st = litert_lm_session_generate_content(session, inputs, 1, &responses);
  auto t1 = std::chrono::steady_clock::now();
  litert_lm_input_data_delete(input);
  if (responses) litert_lm_responses_delete(responses);
  if (st != kLiteRtLmStatusOk) {
    std::cerr << "generate_content failed: " << last_error() << std::endl;
    litert_lm_session_delete(session);
    litert_lm_engine_delete(engine);
    return 1;
  }

  double pp = 0.0;
  double tg = 0.0;
  LiteRtLmBenchmarkInfo* info = nullptr;
  if (litert_lm_session_get_benchmark_info(session, &info) == kLiteRtLmStatusOk && info) {
    size_t n_prefill = 0, n_decode = 0;
    if (litert_lm_benchmark_info_get_num_prefill_turns(info, &n_prefill) == kLiteRtLmStatusOk && n_prefill > 0) {
      litert_lm_benchmark_info_get_prefill_tokens_per_sec_at(info, n_prefill - 1, &pp);
    }
    if (litert_lm_benchmark_info_get_num_decode_turns(info, &n_decode) == kLiteRtLmStatusOk && n_decode > 0) {
      litert_lm_benchmark_info_get_decode_tokens_per_sec_at(info, n_decode - 1, &tg);
    }
    litert_lm_benchmark_info_delete(info);
  }
  litert_lm_session_delete(session);
  litert_lm_engine_delete(engine);

  if (tg <= 0.0) {
    double secs = std::chrono::duration<double>(t1 - t0).count();
    if (secs > 0.0) tg = 48.0 / secs;
  }
  json out = {{"backend", backend}, {"pp", pp}, {"tg", tg}};
  std::cout << out.dump() << std::endl;
  return 0;
}

std::string extract_text(const json& msg) {
  if (!msg.is_object()) return "";
  auto it = msg.find("content");
  if (it == msg.end() || it->is_null()) return "";
  if (it->is_string()) return it->get<std::string>();
  if (it->is_array()) {
    std::string out;
    for (const auto& part : *it) {
      if (part.is_string()) {
        out += part.get<std::string>();
      } else if (part.is_object()) {
        auto t = part.value("type", "");
        if (t == "text" || t.empty()) {
          if (part.contains("text") && part["text"].is_string()) {
            out += part["text"].get<std::string>();
          }
        }
      }
    }
    return out;
  }
  return "";
}

json normalize_message(const json& m) {
  if (!m.is_object()) return json::object();
  json out = m;
  std::string role = out.value("role", "user");
  if (out.contains("content") && out["content"].is_array()) {
    out["content"] = extract_text(out);
  }
  if (role == "assistant" && out.contains("tool_calls") && out["tool_calls"].is_array()) {
    json tcs = json::array();
    for (const auto& tc : out["tool_calls"]) {
      if (!tc.is_object()) continue;
      json copy = tc;
      if (copy.contains("function") && copy["function"].is_object()) {
        auto& fn = copy["function"];
        if (fn.contains("arguments") && fn["arguments"].is_string()) {
          auto parsed = json::parse(fn["arguments"].get<std::string>(), nullptr, false);
          if (!parsed.is_discarded()) fn["arguments"] = parsed;
        }
      }
      tcs.push_back(std::move(copy));
    }
    out["tool_calls"] = std::move(tcs);
  }
  return out;
}

json format_openai_tool_calls(const json& msg, const std::string& id_prefix, size_t& idx) {
  json result = json::array();
  if (!msg.is_object() || !msg.contains("tool_calls") || !msg["tool_calls"].is_array()) {
    return result;
  }
  for (const auto& tc : msg["tool_calls"]) {
    if (!tc.is_object()) continue;
    json fn = tc.value("function", json::object());
    std::string name = fn.value("name", "");
    std::string args_str = "{}";
    if (fn.contains("arguments")) {
      if (fn["arguments"].is_string()) args_str = fn["arguments"].get<std::string>();
      else args_str = fn["arguments"].dump();
    }
    std::string call_id = tc.value("id", "");
    if (call_id.empty()) call_id = id_prefix + "_" + std::to_string(idx);
    ++idx;
    result.push_back({
        {"id", call_id},
        {"type", "function"},
        {"function", {{"name", name}, {"arguments", args_str}}},
    });
  }
  return result;
}

std::string make_chat_id() {
  auto ms = std::chrono::duration_cast<std::chrono::milliseconds>(
                std::chrono::system_clock::now().time_since_epoch())
                .count();
  return "chatcmpl_" + std::to_string(ms);
}

int64_t now_epoch_sec() {
  return std::chrono::duration_cast<std::chrono::seconds>(
             std::chrono::system_clock::now().time_since_epoch())
      .count();
}

struct StreamChunkEvent {
  bool is_final = false;
  std::string text;
  json tool_calls = json::array();
  std::string finish_reason;
  std::string error;
};

struct StreamState {
  std::mutex mu;
  std::condition_variable cv;
  std::queue<StreamChunkEvent> events;
  bool done = false;
};

void stream_callback(void* user_data, const LiteRtLmStreamChunk* chunk) {
  auto* state = static_cast<StreamState*>(user_data);
  if (!state || !chunk) return;
  StreamChunkEvent ev;
  bool is_final = false;
  litert_lm_stream_chunk_is_final(chunk, &is_final);
  ev.is_final = is_final;

  const char* err = nullptr;
  if (litert_lm_stream_chunk_get_error(chunk, &err) == kLiteRtLmStatusOk && err && *err) {
    ev.error = err;
  }
  if (is_final) {
    const char* fr = nullptr;
    if (litert_lm_stream_chunk_get_finish_reason(chunk, &fr) == kLiteRtLmStatusOk && fr && *fr) {
      ev.finish_reason = fr;
    }
  } else {
    const char* raw_text = nullptr;
    if (litert_lm_stream_chunk_get_text(chunk, &raw_text) == kLiteRtLmStatusOk && raw_text && *raw_text) {
      auto parsed = json::parse(raw_text, nullptr, false);
      if (!parsed.is_discarded() && parsed.is_object()) {
        ev.text = extract_text(parsed);
        if (parsed.contains("tool_calls") && parsed["tool_calls"].is_array()) {
          ev.tool_calls = parsed["tool_calls"];
        }
      } else {
        ev.text = raw_text;
      }
    }
  }

  {
    std::lock_guard<std::mutex> lk(state->mu);
    state->events.push(std::move(ev));
    if (is_final) state->done = true;
  }
  state->cv.notify_one();
}

class EngineManager {
 public:
  explicit EngineManager(Options opt) : opt_(std::move(opt)) {}

  ~EngineManager() {
    std::lock_guard<std::mutex> lk(mu_);
    unload_locked();
  }

  bool load_initial() {
    std::lock_guard<std::mutex> lk(mu_);
    return load_with_fallback_locked(/*first_boot=*/true);
  }

  std::string active_backend() const {
    std::lock_guard<std::mutex> lk(status_mu_);
    return active_backend_;
  }

  bool initialized() const {
    return initialized_.load(std::memory_order_acquire);
  }

  bool is_idle() const {
    std::lock_guard<std::mutex> lk(status_mu_);
    return initialized_.load(std::memory_order_acquire) && idle_;
  }

  void maybe_unload_idle() {
    if (opt_.idle_seconds <= 0) return;
    std::lock_guard<std::mutex> lk(mu_);
    if (!engine_ || busy_) return;
    auto elapsed = std::chrono::duration_cast<std::chrono::seconds>(
                       std::chrono::steady_clock::now() - last_used_)
                       .count();
    if (elapsed >= opt_.idle_seconds) {
      std::cerr << "Unloading LiteRT-LM engine after " << elapsed << "s idle" << std::endl;
      unload_locked();
    }
  }

  // Serializes inference requests; caller holds returned lock via run().
  std::mutex& inference_mutex() { return inf_mu_; }

  LiteRtLmEngine* acquire_engine(std::string& err_out) {
    std::lock_guard<std::mutex> lk(mu_);
    busy_ = true;
    last_used_ = std::chrono::steady_clock::now();
    if (engine_) return engine_;
    if (!active_backend_.empty()) {
      std::string model_path = (active_backend_ == "npu" && !opt_.npu_model.empty()) ? opt_.npu_model : opt_.model;
      engine_ = create_engine(opt_, active_backend_, model_path, /*enable_benchmark=*/false, err_out);
      if (engine_) {
        {
          std::lock_guard<std::mutex> slk(status_mu_);
          idle_ = false;
        }
        std::cerr << "Reloaded LiteRT-LM engine on " << active_backend_ << std::endl;
        return engine_;
      }
      std::cerr << "Reload on " << active_backend_ << " failed: " << err_out << "; retrying fallback" << std::endl;
    }
    if (!load_with_fallback_locked(/*first_boot=*/false)) {
      busy_ = false;
      err_out = "No backend could load the model";
      return nullptr;
    }
    return engine_;
  }

  void release_engine() {
    std::lock_guard<std::mutex> lk(mu_);
    busy_ = false;
    last_used_ = std::chrono::steady_clock::now();
  }

  const Options& options() const { return opt_; }

 private:
  void unload_locked() {
    if (engine_) {
      litert_lm_engine_delete(engine_);
      engine_ = nullptr;
    }
    std::lock_guard<std::mutex> slk(status_mu_);
    idle_ = true;
  }

  bool load_with_fallback_locked(bool first_boot) {
    fs::path state_dir = opt_.state_dir;
    if (!state_dir.empty()) {
      std::error_code ec;
      fs::create_directories(state_dir, ec);
    }
    if (first_boot && !state_dir.empty()) {
      fs::path attempt_file = state_dir / "attempt.txt";
      std::string crashed = read_file_trimmed(attempt_file);
      if (!crashed.empty()) {
        if (crashed != "cpu") {
          std::cerr << "Previous startup crashed on backend '" << crashed << "'; adding to failed.txt" << std::endl;
          append_failed(state_dir, crashed);
        } else {
          std::cerr << "Previous startup crashed on backend 'cpu'" << std::endl;
        }
        std::error_code ec;
        fs::remove(attempt_file, ec);
      }
    }

    auto failed = read_failed(state_dir);
    auto candidates = split_csv(opt_.backends);
    if (candidates.empty()) candidates.push_back("cpu");

    for (size_t i = 0; i < candidates.size(); ++i) {
      const std::string& b = candidates[i];
      bool is_last_cpu = (b == "cpu" && i == candidates.size() - 1);
      if (!is_last_cpu && contains(failed, b)) {
        std::cerr << "Skipping previously failed backend: " << b << std::endl;
        continue;
      }
      if (b == "npu") {
        std::error_code ec;
        if (opt_.npu_model.empty() || !fs::is_regular_file(opt_.npu_model, ec)) {
          std::cerr << "Skipping npu: no NPU model file provided" << std::endl;
          continue;
        }
      }
      std::string model_path = (b == "npu") ? opt_.npu_model : opt_.model;
      std::cerr << "Trying backend '" << b << "' with " << model_path << std::endl;
      if (!state_dir.empty()) write_file_sync(state_dir / "attempt.txt", b + "\n");

      std::string err;
      LiteRtLmEngine* eng = create_engine(opt_, b, model_path, /*enable_benchmark=*/false, err);
      if (!state_dir.empty()) {
        std::error_code ec;
        fs::remove(state_dir / "attempt.txt", ec);
      }
      if (eng) {
        engine_ = eng;
        {
          std::lock_guard<std::mutex> slk(status_mu_);
          active_backend_ = b;
          idle_ = false;
        }
        initialized_.store(true, std::memory_order_release);
        last_used_ = std::chrono::steady_clock::now();
        if (!state_dir.empty()) {
          write_file_sync(state_dir / "active.json", json({{"backend", b}}).dump());
        }
        std::cerr << "LiteRT-LM ready on backend: " << b << std::endl;
        return true;
      }
      std::cerr << "Backend '" << b << "' failed: " << err << std::endl;
      if (b != "cpu") append_failed(state_dir, b);
    }
    return false;
  }

  Options opt_;
  mutable std::mutex mu_;
  mutable std::mutex status_mu_;
  std::mutex inf_mu_;
  LiteRtLmEngine* engine_ = nullptr;
  std::string active_backend_;
  std::atomic<bool> initialized_{false};
  bool idle_ = true;
  bool busy_ = false;
  std::chrono::steady_clock::time_point last_used_ = std::chrono::steady_clock::now();
};

std::atomic<bool> g_stop{false};
httplib::Server* g_server = nullptr;

void handle_signal(int) {
  g_stop.store(true);
  if (g_server) g_server->stop();
}

void write_json_error(httplib::Response& res, int status, const std::string& msg) {
  res.status = status;
  res.set_content(json({{"error", {{"message", msg}}}}).dump(), "application/json");
}

struct PreparedConversation {
  LiteRtLmConversation* conv = nullptr;
  LiteRtLmConversationOptionalArgs* opt_args = nullptr;
  LiteRtLmThinkingConfig* thinking = nullptr;
  LiteRtLmSessionConfig* session_cfg = nullptr;
  LiteRtLmSamplerParams* sampler = nullptr;
  std::string last_message_json;

  ~PreparedConversation() {
    if (conv) litert_lm_conversation_delete(conv);
    if (opt_args) litert_lm_conversation_optional_args_delete(opt_args);
    if (thinking) litert_lm_thinking_config_delete(thinking);
    if (session_cfg) litert_lm_session_config_delete(session_cfg);
    if (sampler) litert_lm_sampler_params_delete(sampler);
  }
};

bool prepare_conversation(LiteRtLmEngine* engine, const json& body,
                          PreparedConversation& out, std::string& err_out) {
  if (!body.contains("messages") || !body["messages"].is_array() || body["messages"].empty()) {
    err_out = "messages must be a non-empty array";
    return false;
  }

  json all = json::array();
  for (const auto& m : body["messages"]) all.push_back(normalize_message(m));
  json last = all.back();
  all.erase(all.end() - 1);
  out.last_message_json = last.dump();

  LiteRtLmConversationConfig* cfg = nullptr;
  if (litert_lm_conversation_config_create(&cfg) != kLiteRtLmStatusOk || !cfg) {
    err_out = "conversation_config_create failed: " + last_error();
    return false;
  }

  // Session config (sampler parameters).
  if (body.contains("temperature") || body.contains("top_p") || body.contains("seed")) {
    if (litert_lm_session_config_create(&out.session_cfg) == kLiteRtLmStatusOk && out.session_cfg) {
      bool has_temp = body.contains("temperature") && body["temperature"].is_number();
      bool has_top_p = body.contains("top_p") && body["top_p"].is_number();
      float temp = has_temp ? body["temperature"].get<float>() : 0.7f;
      if (temp < 0.0f) temp = 0.0f;
      LiteRtLmSamplerType stype = (temp == 0.0f) ? kLiteRtLmSamplerTypeGreedy
                                : has_top_p      ? kLiteRtLmSamplerTypeTopP
                                                 : kLiteRtLmSamplerTypeTopK;
      if (litert_lm_sampler_params_create(stype, &out.sampler) == kLiteRtLmStatusOk && out.sampler) {
        if (stype != kLiteRtLmSamplerTypeGreedy) {
          litert_lm_sampler_params_set_top_k(out.sampler, 40);
          if (stype == kLiteRtLmSamplerTypeTopP) {
            float tp = std::clamp(body["top_p"].get<float>(), 0.0f, 1.0f);
            litert_lm_sampler_params_set_top_p(out.sampler, tp);
          }
          litert_lm_sampler_params_set_temperature(out.sampler, temp);
          if (body.contains("seed") && body["seed"].is_number_integer()) {
            litert_lm_sampler_params_set_seed(out.sampler, body["seed"].get<int>());
          }
        }
        litert_lm_session_config_set_sampler_params(out.session_cfg, out.sampler);
      }
      litert_lm_conversation_config_set_session_config(cfg, out.session_cfg);
    }
  }

  if (!all.empty()) {
    litert_lm_conversation_config_set_messages(cfg, all.dump().c_str());
  }

  bool has_tools = body.contains("tools") && body["tools"].is_array() && !body["tools"].empty();
  if (has_tools) {
    litert_lm_conversation_config_set_tools(cfg, body["tools"].dump().c_str());
    litert_lm_conversation_config_set_enable_constrained_decoding(cfg, true);
  }

  // Default to thinking disabled so Qwen3/LFM produce clean answers unless requested.
  bool enable_thinking = false;
  if (body.contains("thinking") && body["thinking"].is_boolean()) {
    enable_thinking = body["thinking"].get<bool>();
  } else if (body.contains("enable_thinking") && body["enable_thinking"].is_boolean()) {
    enable_thinking = body["enable_thinking"].get<bool>();
  }
  if (litert_lm_thinking_config_create(&out.thinking) == kLiteRtLmStatusOk && out.thinking) {
    litert_lm_thinking_config_set_enable_thinking(out.thinking, enable_thinking);
    litert_lm_conversation_config_set_thinking_config(cfg, out.thinking);
  }

  litert_lm_conversation_optional_args_create(&out.opt_args);
  if (out.opt_args) {
    int max_out = 0;
    if (body.contains("max_tokens") && body["max_tokens"].is_number_integer()) {
      max_out = body["max_tokens"].get<int>();
    } else if (body.contains("max_completion_tokens") && body["max_completion_tokens"].is_number_integer()) {
      max_out = body["max_completion_tokens"].get<int>();
    }
    if (max_out > 0) {
      litert_lm_conversation_optional_args_set_max_output_tokens(out.opt_args, max_out);
    }
    if (has_tools && body.contains("tool_choice") && !body["tool_choice"].is_null()) {
      litert_lm_conversation_optional_args_set_tool_choice(out.opt_args, body["tool_choice"].dump().c_str());
    }
  }

  auto st = litert_lm_conversation_create(engine, cfg, &out.conv);
  litert_lm_conversation_config_delete(cfg);
  if (st != kLiteRtLmStatusOk || !out.conv) {
    err_out = "conversation_create failed: " + last_error();
    return false;
  }
  return true;
}

Options parse_args(int argc, char** argv) {
  Options o;
  for (int i = 1; i < argc; ++i) {
    std::string a = argv[i];
    auto next = [&]() -> std::string {
      if (i + 1 >= argc) {
        std::cerr << "Missing value for " << a << std::endl;
        std::exit(2);
      }
      return argv[++i];
    };
    if (a == "--model") o.model = next();
    else if (a == "--npu-model") o.npu_model = next();
    else if (a == "--alias") o.alias = next();
    else if (a == "--host") o.host = next();
    else if (a == "--port") o.port = std::stoi(next());
    else if (a == "--backends") o.backends = next();
    else if (a == "--max-tokens") o.max_tokens = std::stoi(next());
    else if (a == "--threads") o.threads = std::stoi(next());
    else if (a == "--cache-dir") o.cache_dir = next();
    else if (a == "--dispatch-dir") o.dispatch_dir = next();
    else if (a == "--state-dir") o.state_dir = next();
    else if (a == "--idle-seconds") o.idle_seconds = std::stoi(next());
    else if (a == "--probe-backends") o.probe_backends = true;
    else if (a == "--soc") o.soc = next();
    else if (a == "--bench") o.bench_backend = next();
    else {
      std::cerr << "Unknown argument: " << a << std::endl;
      std::exit(2);
    }
  }
  return o;
}

}  // namespace

int main(int argc, char** argv) {
  Options opt = parse_args(argc, argv);

  if (opt.probe_backends) return run_probe(opt);
  if (!opt.bench_backend.empty()) return run_bench(opt);

  if (opt.model.empty()) {
    std::cerr << "--model is required" << std::endl;
    return 2;
  }

  std::string api_key = env_str("LITERTLM_API_KEY");
  EngineManager mgr(opt);

  httplib::Server svr;
  g_server = &svr;
  std::signal(SIGTERM, handle_signal);
  std::signal(SIGINT, handle_signal);

  auto authorized = [&](const httplib::Request& req) {
    if (api_key.empty()) return true;
    std::string auth = req.get_header_value("Authorization");
    const std::string prefix = "Bearer ";
    if (auth.rfind(prefix, 0) != 0) return false;
    return constant_time_equal(auth.substr(prefix.size()), api_key);
  };

  svr.Get("/health", [&](const httplib::Request&, httplib::Response& res) {
    if (!mgr.initialized()) {
      res.status = 503;
      res.set_content(json({{"status", "loading"}}).dump(), "application/json");
      return;
    }
    json body = {{"status", "ok"}, {"backend", mgr.active_backend()}};
    if (mgr.is_idle()) body["idle"] = true;
    res.status = 200;
    res.set_content(body.dump(), "application/json");
  });

  svr.Get("/v1/models", [&](const httplib::Request& req, httplib::Response& res) {
    if (!authorized(req)) return write_json_error(res, 401, "Unauthorized");
    json body = {
        {"object", "list"},
        {"data", json::array({{{"id", mgr.options().alias}, {"object", "model"}, {"owned_by", "litert-lm"}}})},
    };
    res.status = 200;
    res.set_content(body.dump(), "application/json");
  });

  svr.Post("/v1/chat/completions", [&](const httplib::Request& req, httplib::Response& res) {
    if (!authorized(req)) return write_json_error(res, 401, "Unauthorized");
    json body = json::parse(req.body, nullptr, false);
    if (body.is_discarded() || !body.is_object()) {
      return write_json_error(res, 400, "Invalid JSON body");
    }
    if (!mgr.initialized()) {
      return write_json_error(res, 503, "Model is still loading");
    }

    bool stream = body.value("stream", false);
    std::string model_id = body.value("model", mgr.options().alias);
    std::string chat_id = make_chat_id();
    int64_t created = now_epoch_sec();

    if (!stream) {
      std::lock_guard<std::mutex> inf_lk(mgr.inference_mutex());
      std::string err;
      LiteRtLmEngine* engine = mgr.acquire_engine(err);
      if (!engine) return write_json_error(res, 503, err);

      struct ReleaseGuard {
        EngineManager& m;
        ~ReleaseGuard() { m.release_engine(); }
      } guard{mgr};

      PreparedConversation prep;
      if (!prepare_conversation(engine, body, prep, err)) {
        return write_json_error(res, 400, err);
      }
      LiteRtLmJsonResponse* resp = nullptr;
      auto st = litert_lm_conversation_send_message(
          prep.conv, prep.last_message_json.c_str(), nullptr, prep.opt_args, &resp);
      if (st != kLiteRtLmStatusOk || !resp) {
        return write_json_error(res, 500, "Inference failed: " + last_error());
      }
      const char* raw_json = nullptr;
      litert_lm_json_response_get_string(resp, &raw_json);
      json parsed = raw_json ? json::parse(raw_json, nullptr, false) : json::object();
      litert_lm_json_response_delete(resp);
      if (parsed.is_discarded() || !parsed.is_object()) parsed = json::object();

      std::string text = extract_text(parsed);
      size_t tc_idx = 0;
      json tool_calls = format_openai_tool_calls(parsed, "call_" + std::to_string(created), tc_idx);
      std::string finish_reason = !tool_calls.empty() ? "tool_calls" : parsed.value("finish_reason", "stop");
      if (finish_reason.empty()) finish_reason = "stop";

      json message = {{"role", "assistant"}, {"content", text.empty() && !tool_calls.empty() ? json(nullptr) : json(text)}};
      if (!tool_calls.empty()) message["tool_calls"] = tool_calls;

      json out = {
          {"id", chat_id},
          {"object", "chat.completion"},
          {"created", created},
          {"model", model_id},
          {"choices", json::array({{{"index", 0}, {"message", message}, {"finish_reason", finish_reason}}})},
      };
      res.status = 200;
      res.set_content(out.dump(), "application/json");
      return;
    }

    // Streaming SSE response.
    res.status = 200;
    res.set_header("Cache-Control", "no-cache");
    res.set_header("X-Accel-Buffering", "no");
    res.set_chunked_content_provider(
        "text/event-stream",
        [&mgr, body = std::move(body), model_id, chat_id, created](size_t, httplib::DataSink& sink) mutable -> bool {
          std::lock_guard<std::mutex> inf_lk(mgr.inference_mutex());
          std::string err;
          LiteRtLmEngine* engine = mgr.acquire_engine(err);
          if (!engine) {
            std::string payload = "data: " + json({{"error", {{"message", err}}}}).dump() + "\n\n";
            sink.write(payload.data(), payload.size());
            sink.done();
            return false;
          }
          struct ReleaseGuard {
            EngineManager& m;
            ~ReleaseGuard() { m.release_engine(); }
          } guard{mgr};

          PreparedConversation prep;
          if (!prepare_conversation(engine, body, prep, err)) {
            std::string payload = "data: " + json({{"error", {{"message", err}}}}).dump() + "\n\n";
            sink.write(payload.data(), payload.size());
            sink.done();
            return false;
          }

          auto write_sse = [&](const json& obj) -> bool {
            std::string s = "data: " + obj.dump() + "\n\n";
            return sink.write(s.data(), s.size());
          };

          // Initial role chunk.
          write_sse({
              {"id", chat_id},
              {"object", "chat.completion.chunk"},
              {"created", created},
              {"model", model_id},
              {"choices", json::array({{{"index", 0}, {"delta", {{"role", "assistant"}}}, {"finish_reason", nullptr}}})},
          });

          StreamState state;
          auto st = litert_lm_conversation_send_message_stream(
              prep.conv, prep.last_message_json.c_str(), nullptr, prep.opt_args,
              stream_callback, &state);
          if (st != kLiteRtLmStatusOk) {
            write_sse({{"error", {{"message", "stream start failed: " + last_error()}}}});
            std::string done_msg = "data: [DONE]\n\n";
            sink.write(done_msg.data(), done_msg.size());
            sink.done();
            return true;
          }

          bool client_ok = true;
          bool saw_tool_calls = false;
          size_t tc_idx = 0;
          std::string finish_reason = "stop";

          while (true) {
            StreamChunkEvent ev;
            {
              std::unique_lock<std::mutex> lk(state.mu);
              state.cv.wait(lk, [&] { return !state.events.empty(); });
              ev = std::move(state.events.front());
              state.events.pop();
            }
            if (!ev.error.empty()) {
              if (client_ok) write_sse({{"error", {{"message", ev.error}}}});
              if (ev.is_final) break;
              continue;
            }
            if (ev.is_final) {
              if (!ev.finish_reason.empty()) finish_reason = ev.finish_reason;
              if (saw_tool_calls) finish_reason = "tool_calls";
              break;
            }
            if (client_ok && !ev.text.empty()) {
              client_ok = write_sse({
                  {"id", chat_id},
                  {"object", "chat.completion.chunk"},
                  {"created", created},
                  {"model", model_id},
                  {"choices", json::array({{{"index", 0}, {"delta", {{"content", ev.text}}}, {"finish_reason", nullptr}}})},
              });
              if (!client_ok) {
                litert_lm_conversation_cancel_process(prep.conv);
              }
            }
            if (client_ok && !ev.tool_calls.empty()) {
              saw_tool_calls = true;
              json fake_msg = {{"tool_calls", ev.tool_calls}};
              json formatted = format_openai_tool_calls(fake_msg, "call_" + std::to_string(created), tc_idx);
              for (size_t i = 0; i < formatted.size(); ++i) formatted[i]["index"] = i;
              client_ok = write_sse({
                  {"id", chat_id},
                  {"object", "chat.completion.chunk"},
                  {"created", created},
                  {"model", model_id},
                  {"choices", json::array({{{"index", 0}, {"delta", {{"tool_calls", formatted}}}, {"finish_reason", nullptr}}})},
              });
              if (!client_ok) {
                litert_lm_conversation_cancel_process(prep.conv);
              }
            }
          }

          if (client_ok) {
            write_sse({
                {"id", chat_id},
                {"object", "chat.completion.chunk"},
                {"created", created},
                {"model", model_id},
                {"choices", json::array({{{"index", 0}, {"delta", json::object()}, {"finish_reason", finish_reason}}})},
            });
            std::string done_msg = "data: [DONE]\n\n";
            sink.write(done_msg.data(), done_msg.size());
          }
          sink.done();
          return true;
        });
  });

  // Start HTTP listener first so /health returns 503 while model loads.
  std::thread loader([&] {
    if (!mgr.load_initial()) {
      std::cerr << "Fatal: no backend could initialize LiteRT-LM" << std::endl;
      g_stop.store(true);
      svr.stop();
    }
  });

  std::thread idle_watcher([&] {
    while (!g_stop.load()) {
      std::this_thread::sleep_for(std::chrono::seconds(5));
      if (!g_stop.load()) mgr.maybe_unload_idle();
    }
  });

  std::cerr << "litertlm-server listening on " << opt.host << ":" << opt.port << std::endl;
  bool ok = svr.listen(opt.host, opt.port);
  g_stop.store(true);
  if (loader.joinable()) loader.join();
  if (idle_watcher.joinable()) idle_watcher.join();
  g_server = nullptr;
  return (ok && mgr.initialized()) ? 0 : 1;
}
