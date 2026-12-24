#include <jni.h>
#include <string>
#include <vector>
#include <algorithm>
#include <unistd.h>

#include "llama.h"
#include "common.h"
#include "chat.h"
#include "sampling.h"
#include "mtmd.h"
#include "mtmd-helper.h"
#include "logging.h"

extern "C"
JNIEXPORT jstring JNICALL
Java_com_arm_aichat_internal_VisionBridge_analyzeImage(
        JNIEnv *env,
        jobject,
        jstring jmodel_path,
        jstring jmmproj_path,
        jstring jimage_path,
        jstring jprompt) {
    const char * model_path = env->GetStringUTFChars(jmodel_path, nullptr);
    const char * mmproj_path = env->GetStringUTFChars(jmmproj_path, nullptr);
    const char * image_path = env->GetStringUTFChars(jimage_path, nullptr);
    const char * prompt_text = env->GetStringUTFChars(jprompt, nullptr);

    std::string answer;
    llama_model * model = nullptr;
    llama_context * context = nullptr;
    mtmd_context * vision = nullptr;
    mtmd_bitmap * bitmap = nullptr;
    mtmd_input_chunks * chunks = nullptr;
    common_sampler * sampler = nullptr;

    auto cleanup = [&]() {
        if (sampler) common_sampler_free(sampler);
        if (chunks) mtmd_input_chunks_free(chunks);
        if (bitmap) mtmd_bitmap_free(bitmap);
        if (vision) mtmd_free(vision);
        if (context) llama_free(context);
        if (model) llama_model_free(model);
    };

    do {
        llama_model_params model_params = llama_model_default_params();
        model = llama_model_load_from_file(model_path, model_params);
        if (!model) {
            answer = "Не удалось загрузить модель распознавания изображений.";
            break;
        }

        llama_context_params context_params = llama_context_default_params();
        context_params.n_ctx = 4096;
        context_params.n_batch = 1024;
        context_params.n_ubatch = 512;
        const int threads = std::max(2, std::min(4, (int) sysconf(_SC_NPROCESSORS_ONLN) - 2));
        context_params.n_threads = threads;
        context_params.n_threads_batch = threads;
        context = llama_init_from_model(model, context_params);
        if (!context) {
            answer = "Не удалось создать контекст vision-модели.";
            break;
        }

        mtmd_context_params vision_params = mtmd_context_params_default();
        vision_params.n_threads = threads;
        vision_params.print_timings = false;
        vision = mtmd_init_from_file(mmproj_path, model, vision_params);
        if (!vision) {
            answer = "Не удалось загрузить vision-проектор.";
            break;
        }

        mtmd_helper_init_opt image_options = mtmd_helper_init_opt_default();
        auto bitmap_result = mtmd_helper_bitmap_init_from_file(vision, image_path, false, image_options);
        bitmap = bitmap_result.bitmap;
        if (!bitmap) {
            answer = "Не удалось прочитать изображение. Используй JPG или PNG.";
            break;
        }

        auto templates = common_chat_templates_init(model, "");
        const std::string media_marker = mtmd_get_marker(vision);
        common_chat_msg user_message;
        user_message.role = "user";
        user_message.content = std::string(prompt_text) + "\n" + media_marker;
        const std::string formatted = common_chat_format_single(
                templates.get(), {}, user_message, true, true);

        mtmd_input_text input_text = {
            formatted.c_str(),
            formatted.size(),
            true,
            true
        };
        const mtmd_bitmap * bitmaps[] = { bitmap };
        chunks = mtmd_input_chunks_init();
        const int32_t tokenize_result = mtmd_tokenize(
                vision, chunks, &input_text, bitmaps, 1);
        if (tokenize_result != 0) {
            answer = "Не удалось подготовить изображение для анализа (код " +
                    std::to_string(tokenize_result) + ").";
            break;
        }

        llama_pos n_past = 0;
        const int32_t eval_result = mtmd_helper_eval_chunks(
                vision, context, chunks, n_past, 0, 1024, true, &n_past);
        if (eval_result != 0) {
            answer = "Ошибка обработки изображения (код " +
                    std::to_string(eval_result) + ").";
            break;
        }

        common_params_sampling sampling;
        sampling.temp = 0.1f;
        sampler = common_sampler_init(model, sampling);
        if (!sampler) {
            answer = "Не удалось создать генератор ответа vision-модели.";
            break;
        }

        const llama_vocab * vocab = llama_model_get_vocab(model);
        for (int i = 0; i < 768; ++i) {
            const llama_token token = common_sampler_sample(sampler, context, -1);
            common_sampler_accept(sampler, token, true);
            if (llama_vocab_is_eog(vocab, token)) break;

            answer += common_token_to_piece(context, token);
            common_batch batch(context);
            batch.add(token, n_past, 0, true);
            if (llama_process(context, LLAMA_PROCESS_TYPE_DECODE, batch.get()) != 0) {
                answer += "\n[Генерация остановлена: ошибка декодирования.]";
                break;
            }
            ++n_past;
        }

        if (answer.empty()) answer = "Модель не вернула описание изображения.";
    } while (false);

    cleanup();
    env->ReleaseStringUTFChars(jmodel_path, model_path);
    env->ReleaseStringUTFChars(jmmproj_path, mmproj_path);
    env->ReleaseStringUTFChars(jimage_path, image_path);
    env->ReleaseStringUTFChars(jprompt, prompt_text);
    return env->NewStringUTF(answer.c_str());
}
