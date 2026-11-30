// PAL ugovor za HTTP (MW-13): jednostavan GET nad TCP soketom (HTTP/1.0, bez spoljnih biblioteka).
// C++ ekvivalent m11.core.platform.Http.URL_CONNECTION.
#pragma once

#include <stdexcept>
#include <string>

namespace m11 {

class HttpException : public std::runtime_error {
public:
    HttpException(const std::string &message, int status) : std::runtime_error(message), status(status) {}
    const int status; // -1 = mreža / istek roka
};

/** GET http://host[:port]/putanja; vraća telo odgovora sa statusom 200. @throws HttpException */
std::string httpGet(const std::string &url, int timeoutMs);

} // namespace m11
