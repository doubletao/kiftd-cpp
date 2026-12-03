#include "pdf_renderer.h"

#include <mupdf/fitz.h>
#include <chrono>
#include <iostream>
#include <mutex>
#include <sstream>

namespace kiftd {

namespace {
std::mutex g_render_mutex;

long long ms_since(std::chrono::steady_clock::time_point t0) {
    return std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now() - t0).count();
}
}

PdfRenderer& PdfRenderer::instance() {
    static PdfRenderer r;
    return r;
}

int PdfRenderer::page_count(const std::string& pdf_path) {
    std::lock_guard<std::mutex> lock(g_render_mutex);
    fz_context* ctx = fz_new_context(nullptr, nullptr, FZ_STORE_DEFAULT);
    if (!ctx) return -1;
    int pages = -1;
    fz_try(ctx) {
        fz_register_document_handlers(ctx);
        fz_document* doc = fz_open_document(ctx, pdf_path.c_str());
        pages = fz_count_pages(ctx, doc);
        fz_drop_document(ctx, doc);
    }
    fz_catch(ctx) {
        fz_report_error(ctx);
        pages = -1;
    }
    fz_drop_context(ctx);
    return pages;
}

bool PdfRenderer::render_page(const std::string& pdf_path, int page_no, int target_width,
                              std::vector<unsigned char>& jpeg_out, int& total_pages_out,
                              int& height_out) {
    std::lock_guard<std::mutex> lock(g_render_mutex);
    fz_context* ctx = fz_new_context(nullptr, nullptr, FZ_STORE_DEFAULT);
    if (!ctx) return false;

    bool ok = false;
    fz_try(ctx) {
        fz_register_document_handlers(ctx);
        auto t_open = std::chrono::steady_clock::now();
        fz_document* doc = fz_open_document(ctx, pdf_path.c_str());
        int total = fz_count_pages(ctx, doc);
        total_pages_out = total;
        if (total <= 0) { fz_throw(ctx, FZ_ERROR_GENERIC, "no pages"); }
        long long open_ms = ms_since(t_open);

        int idx = page_no - 1;
        if (idx < 0) idx = 0;
        if (idx >= total) idx = total - 1;

        auto t_draw = std::chrono::steady_clock::now();
        fz_page* page = fz_load_page(ctx, doc, idx);

        // scale = requested pixel width / page width in points (72dpi)
        fz_rect bounds = fz_bound_page(ctx, page);
        float pw = bounds.x1 - bounds.x0;
        float zoom = (pw > 0) ? (float)target_width / pw : 1.0f;
        fz_matrix ctm = fz_scale(zoom, zoom);

        // Draw onto a flat RGB pixmap (white background, no alpha - JPEG has none)
        fz_rect irect = fz_transform_rect(bounds, ctm);
        fz_irect area = fz_round_rect(irect);
        fz_pixmap* pix = fz_new_pixmap_with_bbox(ctx, fz_device_rgb(ctx), area, nullptr, 0);
        fz_clear_pixmap_with_value(ctx, pix, 0xff);

        fz_device* dev = fz_new_draw_device(ctx, ctm, pix);
        fz_run_page(ctx, page, dev, fz_identity, nullptr);
        fz_close_device(ctx, dev);
        fz_drop_device(ctx, dev);
        long long draw_ms = ms_since(t_draw);

        auto t_enc = std::chrono::steady_clock::now();
        fz_buffer* buf = fz_new_buffer_from_pixmap_as_jpeg(
            ctx, pix, fz_default_color_params, 85, 0);

        jpeg_out.assign(buf->data, buf->data + buf->len);
        height_out = pix->h;
        ok = !jpeg_out.empty();
        std::cerr << "[pdf] page=" << page_no << " open=" << open_ms
                  << "ms draw=" << draw_ms << "ms enc=" << ms_since(t_enc)
                  << "ms jpeg=" << jpeg_out.size() / 1024 << "KB" << std::endl;

        fz_drop_buffer(ctx, buf);
        fz_drop_pixmap(ctx, pix);
        fz_drop_page(ctx, page);
        fz_drop_document(ctx, doc);
    }
    fz_catch(ctx) {
        std::cerr << "[pdf] render exception: ";
        fz_report_error(ctx);
        std::cerr << std::endl;
        ok = false;
    }
    // fz_catch's macro dereferences ctx, so the context must be dropped
    // AFTER the try/catch block, never inside fz_always
    fz_drop_context(ctx);
    return ok;
}

bool PdfRenderer::page_sizes(const std::string& pdf_path, int target_width,
                             std::vector<int>& heights_out, int& total_pages_out) {
    std::lock_guard<std::mutex> lock(g_render_mutex);
    fz_context* ctx = fz_new_context(nullptr, nullptr, FZ_STORE_DEFAULT);
    if (!ctx) return false;

    bool ok = false;
    fz_try(ctx) {
        fz_register_document_handlers(ctx);
        auto t0 = std::chrono::steady_clock::now();
        fz_document* doc = fz_open_document(ctx, pdf_path.c_str());
        int total = fz_count_pages(ctx, doc);
        total_pages_out = total;
        if (total <= 0) { fz_throw(ctx, FZ_ERROR_GENERIC, "no pages"); }

        heights_out.clear();
        heights_out.reserve(total);
        for (int i = 0; i < total; ++i) {
            fz_page* page = fz_load_page(ctx, doc, i);
            // Same bounds math as render_page: zoom from page width, then
            // round the transformed rect — matches the rendered pixmap height.
            fz_rect bounds = fz_bound_page(ctx, page);
            float pw = bounds.x1 - bounds.x0;
            float zoom = (pw > 0) ? (float)target_width / pw : 1.0f;
            fz_irect area = fz_round_rect(fz_transform_rect(bounds, fz_scale(zoom, zoom)));
            heights_out.push_back(area.y1 - area.y0);
            fz_drop_page(ctx, page);
        }
        std::cerr << "[pdf] page_sizes pages=" << total
                  << " scan=" << ms_since(t0) << "ms" << std::endl;
        ok = true;
        fz_drop_document(ctx, doc);
    }
    fz_catch(ctx) {
        std::cerr << "[pdf] page_sizes exception: ";
        fz_report_error(ctx);
        std::cerr << std::endl;
        ok = false;
        heights_out.clear();
    }
    fz_drop_context(ctx);
    return ok;
}

} // namespace kiftd
