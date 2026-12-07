# Chess Ception test system

Linux hardware and runtime snapshot captured on 2026-12-06. This is the laptop used to investigate desktop resize issues and test local SCP-1875 dialogue.

## Hardware

| Component | Observed configuration |
| --- | --- |
| Laptop | HP ZBook Firefly 14 inch G11 Mobile Workstation PC, product version SBKPFV3 |
| Mainboard and firmware | HP 8CD1, UEFI W70 Ver. 01.08.01, embedded controller 02.54.00 |
| CPU | Intel Core Ultra 7 155H (Meteor Lake), x86-64, 16 physical cores and 22 logical CPUs. Linux reports a maximum of 4.80 GHz, AVX2, and microcode 0x2b. |
| CPU cache | 544 KiB L1 data and 896 KiB L1 instruction in aggregate, 18 MiB L2 in aggregate, 24 MiB L3 |
| RAM | 32 GiB SK hynix DDR5-5600 installed, 30.80 GiB available to Linux |
| Swap | 16 GiB swap file |
| Storage | 1 TB Samsung MZVL41T0HBLB-00BH1 NVMe, PM9B1 controller, 953.9 GiB exposed. The disk has a 2 GiB FAT32 partition and a 951.9 GiB Btrfs partition. |
| Active GPU | Integrated Intel Graphics (Meteor Lake, PCI `8086:7dd5`), bound to `i915` |
| Built-in display | 14-inch BOE panel (`BOE0C32`), 1920 × 1200 at 60 Hz over eDP |
| Wi-Fi | Intel Wi-Fi 6E AX211, `iwlwifi` |
| Audio | Intel Meteor Lake-P HD Audio, `sof-audio-pci-intel-mtl` |
| NPU | Intel integrated NPU, PCI `8086:7d1d`, `intel_vpu` |
| I/O controllers | Intel Thunderbolt DMA and USB xHCI controllers |

### NVIDIA was disabled for the December 6 snapshot

The owner identified the discrete adapter as an NVIDIA RTX A500 Laptop GPU and disabled it for this snapshot because of driver issues on this laptop. Linux enumerated only the Intel GPU, and neither `nvidia` nor `nouveau` was loaded. The kernel command line included `module_blacklist=nouveau`. See [compute-only CUDA setup](CUDA.MD) for using NVIDIA for Granite with Intel driving the display.

## Linux display stack

| Component | Observed configuration |
| --- | --- |
| OS and boot | Arch Linux x86-64, kernel `7.3.6-arch1-2`, systemd `262.2-1`, systemd-boot |
| Compositor | Umbriel 0.1.0 on Wayland, package build `0.1.0.r1776.298228b` |
| Display scale | 125% on the built-in panel. The XWayland session reports a 1536 × 960 logical mode for the 1920 × 1200 panel. |
| XWayland | `24.1.15-1` |
| Intel graphics userspace | Mesa 26.3.1, Intel Vulkan package 26.3.1, OpenGL 4.6 with direct rendering on Mesa Intel Graphics (MTL) |

The app uses Compose Desktop on the JVM. Its Linux default is Skiko software rendering unless a renderer is explicitly configured. The December 6 dialogue benchmark used the CPU.

## App and build runtime

| Component | Version |
| --- | --- |
| Java | Arch OpenJDK 21.0.13.1+2, 64-bit |
| Gradle wrapper | 9.6.0 |
| Kotlin | 2.2.20 |
| Compose Desktop | 1.9.3 |
| Skiko Linux runtime | 0.9.22.2 |
| Native toolchain | CMake 4.5.1, GCC 16.2.1, PCRE2 10.49, nlohmann-json 3.12.0 |

Collected with `lscpu`, `lspci -nnk`, `lsblk`, `free`, `swapon`, `edid-decode`, `fastfetch`, `xrandr`, `glxinfo`, `pacman -Q`, `java -version`, and Linux sysfs. See the [device benchmarks](BENCHMARKS.MD) for the chess and Granite timings.

## December 7 benchmark configuration

The same laptop ran Arch kernel `7.3.7-arch1-1` on AC with the `powersave` governor. Intel graphics remained bound to `i915`. Linux also enumerated the RTX A500 Laptop GPU at PCI `10de:25bb` with 4,096 MiB of VRAM, bound to the NVIDIA open kernel module. `nvidia-smi` reported driver `620.85.02` and display output disabled. The CUDA toolkit was `13.5.0` and the benchmark used precompiled SM 86 kernels. This configuration enabled CUDA compute while the NVIDIA adapter stayed out of the display path. The owner’s earlier decision to disable NVIDIA followed driver issues on this laptop. [December 7 benchmarks](BENCHMARKS.MD)
