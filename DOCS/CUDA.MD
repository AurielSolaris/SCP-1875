# CUDA inference with Intel driving the display

The optional CUDA backend accelerates the attention projections, feed-forward projections, and output logits of supported Granite and dense Qwen models. It uploads their GGUF weights in the original packed format. Q6_K, Q8_0, F32, F16, and BF16 have dedicated CUDA projection kernels. Position encoding, attention, the FP32 KV cache, sampling, and tokenization remain on the CPU. The chess engine still runs on the JVM.

CUDA is independent of the desktop renderer. Keep the internal panel and compositor on Intel, and launch Chess Ception normally. The inference backend uses the NVIDIA compute driver directly. [NVIDIA Optimus compute guide](https://wiki.archlinux.org/title/NVIDIA_Optimus#Use_NVIDIA_graphics_only_for_CUDA)

## Build the precompiled kernels

On Arch with the stock `linux` kernel and a supported Turing or newer card, the relevant packages are `nvidia-open`, `nvidia-utils`, and `cuda`. Use `lspci -nnk -d 10de:` and `nvidia-smi` to check which GPU is exposed and whether the compute driver can use it. An adapter disabled at the firmware or PCI level has to be visible to Linux before CUDA can use it. [Arch driver package transition](https://archlinux.org/news/nvidia-590-driver-drops-pascal-support-main-packages-switch-to-open-kernel-modules/)

On the HP ZBook Firefly G11, choose **F10 → Advanced → Built-In Device Options → Graphics → Hybrid Graphics** to expose the A500 while Intel remains the display source. **UMA Graphics** hides the A500 from Linux. If Arch installed a new kernel along with the NVIDIA package, boot that kernel before checking `nvidia-smi`. [HP ZBook graphics modes](https://support.hp.com/nz-en/document/ish_11059579-11059627-16)

```sh
cmake -S inference -B inference/build/cuda \
  -DCMAKE_BUILD_TYPE=Release -DSCP_ENABLE_CUDA=ON \
  -DCMAKE_CUDA_COMPILER=/opt/cuda/bin/nvcc
cmake --build inference/build/cuda --parallel
ctest --test-dir inference/build/cuda --output-on-failure
```

The release build uses `-O2` for CUDA host and device code and for the native loader and JNI bridge. The CPU inference loop retains its existing `-O3` setting. NVCC embeds precompiled GPU machine code for SM 75, 80, 86, 89, and 90. It also embeds compute 90 PTX for driver JIT on compatible newer devices. To build native machine code for a different GPU, set `CMAKE_CUDA_ARCHITECTURES` at configuration time. For example, use `-DCMAKE_CUDA_ARCHITECTURES=120-real` for a device that reports compute capability 12.0. There are no runtime graphics shaders or graphics API calls in the CUDA path.

The December 7 test system reported an **NVIDIA RTX A500 Laptop GPU** with 4,096 MiB of VRAM and display output disabled. This Ampere card is covered by the precompiled SM 86 image. For an A500-only build, set `-DCMAKE_CUDA_ARCHITECTURES=86-real`. Its 4 GB of VRAM is shared by the CUDA driver and any other GPU processes. Granite 4.2 3B Q6_K requires roughly the size of its 2.8 GiB GGUF file for packed projections, with additional CUDA workspace. [NVIDIA supported GPUs](https://download.nvidia.com/XFree86/Linux-x86_64/595.84/README/supportedchips.html) · [RTX A500 Laptop GPU specifications](https://www.notebookcheck.net/NVIDIA-RTX-A500-Laptop-GPU-GPU-Benchmarks-and-Specs.615863.0.html)

## Run

```sh
export CHESS_INFERENCE_BACKEND=cuda
export CHESS_INFERENCE_LIBRARY="$PWD/inference/build/cuda/libchessception_inference.so"
./gradlew :desktop:run
```

- `cpu` is the default for a CPU-only build. CUDA builds default to `auto`.
- `cuda` requires the CUDA build, a CUDA-visible GPU, and enough free VRAM for the packed projection weights. A failure is shown as a dialogue model-load error.
- `auto` tries CUDA during model loading and falls back to CPU if it cannot initialize the GPU, upload the weights, or run its first projection. Startup reports the selected backend. A failure after CUDA has started is reported to the user.
- `CUDA_VISIBLE_DEVICES` can select a particular compute GPU. The window, rendering backend, and chess search are unaffected by this selection.

The CLI can check backend selection and time the same prompt sizes using either path.

```sh
CHESS_INFERENCE_BACKEND=cuda inference/build/cuda/scp-infer "$CHESS_INFERENCE_MODEL" backend
printf '[8,32,64]' | CHESS_INFERENCE_BACKEND=cuda \
  inference/build/cuda/scp-infer "$CHESS_INFERENCE_MODEL" benchmark 4
```

The CUDA test compares each supported projection format and several batch sizes against CPU reference results when a compute device is available. With no usable CUDA device it reports a skip. Actual speed depends on GPU, VRAM, PCIe transfers, and host attention time.

The December 7 report measures the CPU and SM 86 CUDA builds on the same four Q6_K checkpoints and records sampled device memory. [CPU and CUDA benchmark results](BENCHMARKS.MD#native-model-inference)
