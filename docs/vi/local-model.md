# Mô hình cục bộ { #local-models }

NOIR có thể nhập các mô hình ngôn ngữ GGUF cho suy luận trên thiết bị llama.cpp.

## Nhập khẩu { #import }

Mở **Cài đặt → Nhà cung cấp → Cục bộ** và nhập tệp GGUF. NOIR sao chép mô hình vào bộ nhớ do ứng dụng quản lý; Một tệp chiếu đa phương thức tùy chọn có thể được liên kết khi được hỗ trợ. Các mô hình đã nhập được bật tự động và có thể được chọn từ **Cài đặt → Mô hình** hoặc bộ chọn mô hình trò chuyện.

Chọn **Mô hình đề xuất** Trong trình chỉnh sửa mô hình cục bộ hoặc trong khi thiết lập. Nhấn vào biểu tượng tải xuống để bắt đầu. Nhấn vào vòng để tạm dừng, sau đó tiếp tục bằng biểu tượng phát hoặc xóa một phần tải xuống với ×.

Chọn từ Qwen3.5 (0,8b, 2b, 4b), Gemma 4 (E2B, E4B) và MiniCPM5 (1B, 2B). Trên các thiết bị có bộ nhớ hạn chế, hãy thử QWEN3.5 0.8b hoặc MiniCPM5 1B trước. Đối với Qwen3.5 và Gemma 4, hãy chọn **mmproj** trước khi tải xuống để bao gồm máy chiếu thị giác phù hợp cho đầu vào hình ảnh. Kích thước và tiến độ sau đó bao gồm cả hai tệp. Chỉ để nó bỏ chọn cho văn bản.

Trên Pixel, **Mô hình cho Pixel của bạn** mở danh sách mô hình `.litertlm` với tệp phù hợp cho chip của bạn. Tensor G3 đến G6 có mô hình dành cho TPU. Mô hình ghi **GPU / CPU** dùng CPU trừ khi bạn bật tăng tốc phần cứng. Gemma 4 dùng được công cụ, xem được hình ảnh và suy nghĩ trước khi trả lời. Qwen3 dùng được công cụ và suy nghĩ. Gemma 3 chỉ có văn bản.

Khi mở, NOIR cũng hỏi Hugging Face danh sách hiện tại các mô hình trò chuyện của LiteRT Community không cần đăng nhập và vừa với bộ nhớ điện thoại. Các mô hình NOIR đã thử được xếp trước. Những mô hình khác chưa được thử và khả năng tùy theo từng mô hình. Khi không có mạng, bạn sẽ thấy danh sách gần nhất.

**Dành cho các Pixel khác** liệt kê các tệp dành cho chip Tensor khác. Chúng có thể không chạy trên máy của bạn.

Trên điện thoại khác, danh sách này có tên **Mô hình cho điện thoại của bạn**. Mô hình ghi **GPU / CPU** chạy được trên mọi điện thoại 64-bit. Nếu bản dựng này dùng được NPU của máy, các tệp dành riêng cho chip của bạn sẽ đứng đầu.

## Cấu hình và sử dụng { #configure-and-use }

Bối cảnh và khả năng tạo mô hình cụ thể phụ thuộc vào GGUF và bộ nhớ thiết bị có sẵn. Kích thước và mô hình ngữ cảnh lớn yêu cầu nhiều RAM hơn và có thể bị chậm hoặc không thành công trên các thiết bị bị ràng buộc.

## Tăng tốc phần cứng { #hardware-acceleration }

Mô hình GGUF cục bộ chạy trên CPU cho đến khi bạn chọn khác. **Cài đặt → Tăng tốc phần cứng** cho biết NOIR có thể dùng những bộ xử lý nào khác trên điện thoại của bạn:

- **GPU**: OpenCL trên điện thoại Snapdragon có Adreno 7xx hoặc 8xx, và Vulkan trên mọi điện thoại hỗ trợ Vulkan 1.2 như Pixel, Samsung hoặc MediaTek. Cả hai đang thử nghiệm. Trên GPU PowerVR (Pixel 10), Vulkan trả lời sai với tệp từ `Q2_K` đến `Q6_K`, nên NOIR chạy chúng trên CPU.
- **NPU**: chip Snapdragon có Hexagon v73 trở lên. Đang thử nghiệm và chỉ có trong bản dựng dùng Hexagon SDK của Qualcomm.
- **NPU (.litertlm)**: MediaTek Dimensity 8100 đến 9500. Được dùng tự động bởi mô hình `.litertlm` tạo cho đúng chip đó. Với Snapdragon, trước tiên hãy nhập thư viện của Qualcomm trong **Snapdragon NPU** ở cùng trang. Nếu một mô hình làm ứng dụng bị đóng, NOIR ngừng dùng NPU cho mô hình đó đến khi kiểm tra tốc độ thành công.
- **Pixel TPU**: Mô hình `.litertlm` được tạo cho nó sẽ tự động dùng. Các mô hình `.litertlm` khác dùng GPU hoặc CPU.

**Tự động** chạy một bài kiểm tra tốc độ ngắn trên trang đó. Chỉ dùng GPU hoặc NPU nếu nhanh hơn CPU ít nhất 20% và trả lời đúng.

Hãy chạy **So sánh tốc độ** trước khi chọn. Phần này cũng hiện câu trả lời của mô hình: nếu vô nghĩa, hãy dùng CPU. GPU không phải lúc nào cũng nhanh hơn. Lần khởi động đầu trên GPU lâu hơn vì phải biên dịch chương trình. Tệp `Q4_0` thường chạy tốt nhất.

Nếu không tải được mô hình, NOIR dùng CPU. Nếu trình điều khiển làm ứng dụng gặp sự cố, NOIR quay lại CPU ở lần khởi động sau. GPU và NPU luôn dùng bộ nhớ đệm KV F16. Hình ảnh và embedding vẫn chạy trên CPU.

## Xóa bỏ { #delete }

Xóa một mô hình cục bộ đã nhập sẽ loại bỏ GGUF được quản lý của NOIR và tệp chiếu liên quan. Nó không xóa một tệp nguồn không liên quan bên ngoài bộ nhớ được quản lý của NOIR.

Xem lại [Mô hình](models.md), [Tham số tạo nội dung](generation.md), và [Quyền riêng tư và bảo mật](privacy.md). Chỉ có phiên bản F-Droid bao gồm môi trường cách ly Alpine riêng biệt. Bạn không cần nó để chạy các mô hình với llama.cpp.
