cmake_minimum_required(VERSION 3.22)
project(rtlsdr_jni C)

set(CMAKE_C_STANDARD 11)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
add_compile_options(-w -fvisibility=hidden)

# --- libusb (vendored, Android/linux_usbfs backend) ---
add_library(usb STATIC
    libusb/core.c libusb/descriptor.c libusb/hotplug.c libusb/io.c
    libusb/sync.c libusb/strerror.c
    libusb/os/linux_usbfs.c libusb/os/events_posix.c
    libusb/os/threads_posix.c libusb/os/linux_netlink.c)
target_include_directories(usb PUBLIC libusb PRIVATE libusb/os .)
target_compile_definitions(usb PRIVATE _GNU_SOURCE)
target_compile_options(usb PRIVATE -pthread)

# --- librtlsdr (RTL-SDR Blog fork, V3/V4 support) ---
add_library(rtlsdrlib STATIC
    rtlsdr/librtlsdr.c rtlsdr/tuner_e4k.c rtlsdr/tuner_fc0012.c
    rtlsdr/tuner_fc0013.c rtlsdr/tuner_fc2580.c rtlsdr/tuner_r82xx.c)
target_include_directories(rtlsdrlib PUBLIC rtlsdr/include)
target_link_libraries(rtlsdrlib PUBLIC usb)

# --- JNI bridge ---
add_library(rtlsdr_jni SHARED rtlsdr_jni.c)
target_link_libraries(rtlsdr_jni rtlsdrlib log)
