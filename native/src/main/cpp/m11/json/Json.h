// Minimalni JSON parser bez spoljnih zavisnosti (samo standardna biblioteka). C++ port m11.core.json.Json:
// objekti, nizovi, stringovi (sa \uXXXX → UTF-8), brojevi, true/false, null.
#pragma once

#include <cstdint>
#include <stdexcept>
#include <string>
#include <vector>

namespace m11::json {

class Value {
public:
    enum class Type { Null, Bool, Number, String, Array, Object };

    Type type = Type::Null;
    bool boolean = false;
    double number = 0;
    std::string string;
    std::vector<Value> items;       // niz
    std::vector<std::string> keys;  // objekat: ključevi …
    std::vector<Value> values;      // … i vrednosti istim redom

    bool isNull() const { return type == Type::Null; }
    bool isObject() const { return type == Type::Object; }
    bool isArray() const { return type == Type::Array; }

    /** Član objekta, ili nullptr ako ne postoji (ili vrednost nije objekat). */
    const Value *get(const std::string &key) const;
    /** String član ili prazan string ako ne postoji. */
    std::string str(const std::string &key) const;
    /** Obavezan string član. @throws std::invalid_argument */
    std::string reqStr(const std::string &key) const;
    /** Obavezan brojni član. @throws std::invalid_argument */
    int64_t reqLong(const std::string &key) const;
};

/** @throws std::invalid_argument za neispravan JSON */
Value parse(const std::string &text);

} // namespace m11::json
