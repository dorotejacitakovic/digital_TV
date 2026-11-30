#include "Json.h"

#include <cstdlib>

namespace m11::json {

namespace {

class Parser {
public:
    explicit Parser(const std::string &s) : s_(s) {}

    Value parseAll() {
        Value v = value();
        ws();
        if (pos_ != s_.size()) fail("višak sadržaja posle vrednosti");
        return v;
    }

private:
    [[noreturn]] void fail(const std::string &what) const {
        throw std::invalid_argument("JSON: " + what + " (pozicija " + std::to_string(pos_) + ")");
    }

    void ws() {
        while (pos_ < s_.size() && (s_[pos_] == ' ' || s_[pos_] == '\t' || s_[pos_] == '\r' || s_[pos_] == '\n')) pos_++;
    }

    char peek() {
        ws();
        if (pos_ >= s_.size()) fail("neočekivan kraj");
        return s_[pos_];
    }

    void expect(char c) {
        if (peek() != c) fail(std::string("očekivano '") + c + "'");
        pos_++;
    }

    bool literal(const char *word) {
        size_t n = std::char_traits<char>::length(word);
        if (s_.compare(pos_, n, word) == 0) {
            pos_ += n;
            return true;
        }
        return false;
    }

    Value value() {
        char c = peek();
        Value v;
        if (c == '{') {
            pos_++;
            v.type = Value::Type::Object;
            if (peek() == '}') {
                pos_++;
                return v;
            }
            while (true) {
                if (peek() != '"') fail("ključ objekta mora biti string");
                v.keys.push_back(string());
                expect(':');
                v.values.push_back(value());
                char d = peek();
                pos_++;
                if (d == '}') return v;
                if (d != ',') fail("očekivano ',' ili '}'");
            }
        }
        if (c == '[') {
            pos_++;
            v.type = Value::Type::Array;
            if (peek() == ']') {
                pos_++;
                return v;
            }
            while (true) {
                v.items.push_back(value());
                char d = peek();
                pos_++;
                if (d == ']') return v;
                if (d != ',') fail("očekivano ',' ili ']'");
            }
        }
        if (c == '"') {
            v.type = Value::Type::String;
            v.string = string();
            return v;
        }
        if (literal("true")) {
            v.type = Value::Type::Bool;
            v.boolean = true;
            return v;
        }
        if (literal("false")) {
            v.type = Value::Type::Bool;
            return v;
        }
        if (literal("null")) return v;
        if (c == '-' || (c >= '0' && c <= '9')) {
            const char *start = s_.c_str() + pos_;
            char *end = nullptr;
            v.type = Value::Type::Number;
            v.number = std::strtod(start, &end);
            if (end == start) fail("neispravan broj");
            pos_ += size_t(end - start);
            return v;
        }
        fail("neočekivan znak");
    }

    static void utf8(std::string &out, uint32_t cp) {
        if (cp < 0x80) {
            out += char(cp);
        } else if (cp < 0x800) {
            out += char(0xC0 | (cp >> 6));
            out += char(0x80 | (cp & 0x3F));
        } else if (cp < 0x10000) {
            out += char(0xE0 | (cp >> 12));
            out += char(0x80 | ((cp >> 6) & 0x3F));
            out += char(0x80 | (cp & 0x3F));
        } else {
            out += char(0xF0 | (cp >> 18));
            out += char(0x80 | ((cp >> 12) & 0x3F));
            out += char(0x80 | ((cp >> 6) & 0x3F));
            out += char(0x80 | (cp & 0x3F));
        }
    }

    uint32_t hex4() {
        if (pos_ + 4 > s_.size()) fail("nedovršen \\u");
        uint32_t v = 0;
        for (int i = 0; i < 4; i++) {
            char h = s_[pos_++];
            v <<= 4;
            if (h >= '0' && h <= '9') v |= uint32_t(h - '0');
            else if (h >= 'a' && h <= 'f') v |= uint32_t(h - 'a' + 10);
            else if (h >= 'A' && h <= 'F') v |= uint32_t(h - 'A' + 10);
            else fail("neispravan \\u");
        }
        return v;
    }

    std::string string() {
        expect('"');
        std::string out;
        while (true) {
            if (pos_ >= s_.size()) fail("nedovršen string");
            char c = s_[pos_++];
            if (c == '"') return out;
            if (c != '\\') {
                out += c;
                continue;
            }
            if (pos_ >= s_.size()) fail("nedovršen escape");
            char e = s_[pos_++];
            switch (e) {
                case '"': out += '"'; break;
                case '\\': out += '\\'; break;
                case '/': out += '/'; break;
                case 'b': out += '\b'; break;
                case 'f': out += '\f'; break;
                case 'n': out += '\n'; break;
                case 'r': out += '\r'; break;
                case 't': out += '\t'; break;
                case 'u': {
                    uint32_t cp = hex4();
                    if (cp >= 0xD800 && cp <= 0xDBFF && s_.compare(pos_, 2, "\\u") == 0) {
                        pos_ += 2;
                        uint32_t lo = hex4();
                        cp = 0x10000 + ((cp - 0xD800) << 10) + (lo - 0xDC00);
                    }
                    utf8(out, cp);
                    break;
                }
                default: fail("nepoznat escape");
            }
        }
    }

    const std::string &s_;
    size_t pos_ = 0;
};

} // namespace

const Value *Value::get(const std::string &key) const {
    if (type != Type::Object) return nullptr;
    for (size_t i = 0; i < keys.size(); i++)
        if (keys[i] == key) return &values[i];
    return nullptr;
}

std::string Value::str(const std::string &key) const {
    const Value *v = get(key);
    return v && v->type == Type::String ? v->string : std::string();
}

std::string Value::reqStr(const std::string &key) const {
    const Value *v = get(key);
    if (!v || v->type != Type::String) throw std::invalid_argument("nedostaje string polje '" + key + "'");
    return v->string;
}

int64_t Value::reqLong(const std::string &key) const {
    const Value *v = get(key);
    if (!v || v->type != Type::Number) throw std::invalid_argument("nedostaje brojno polje '" + key + "'");
    return int64_t(v->number);
}

Value parse(const std::string &text) { return Parser(text).parseAll(); }

} // namespace m11::json
