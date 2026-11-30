#pragma once
#include <string>
#include <vector>

namespace kiftd {

// Server-side PDF page rendering via muPDF.
// All calls serialize on a global mutex (rendering a page takes ~100-300ms).
class PdfRenderer {
public:
    static PdfRenderer& instance();

    PdfRenderer(const PdfRenderer&) = delete;
    PdfRenderer& operator=(const PdfRenderer&) = delete;

    // Total page count, -1 on failure
    int page_count(const std::string& pdf_path);

    // Render 1-based page to JPEG bytes at the given pixel width.
    // Returns false on failure. total_pages_out receives the document page
    // count, height_out the rendered pixel height of this page.
    bool render_page(const std::string& pdf_path, int page_no, int target_width,
                     std::vector<unsigned char>& jpeg_out, int& total_pages_out,
                     int& height_out);

private:
    PdfRenderer() = default;
};

} // namespace kiftd
