#pragma once
#include <cstddef>
#include <cstdint>
#include <span>

template<class T> std::span<T> foreignBuffer(T* address,size_t length){
    if(!address || length>SIZE_MAX/sizeof(T))return {};
#pragma clang unsafe_buffer_usage begin
    return std::span<T>(address,length);
#pragma clang unsafe_buffer_usage end
}
