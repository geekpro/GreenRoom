// Does the engine run here? One session shares a file, another downloads it: encrypted, on this computer only.
#include <libtorrent/alert_types.hpp>
#include <libtorrent/create_torrent.hpp>
#include <libtorrent/peer_info.hpp>
#include <libtorrent/read_resume_data.hpp>
#include <libtorrent/session.hpp>
#include <libtorrent/session_params.hpp>
#include <libtorrent/torrent_info.hpp>
#include <libtorrent/torrent_status.hpp>
#include <libtorrent/version.hpp>
#include <libtorrent/write_resume_data.hpp>
#include <openssl/crypto.h>
#include <chrono>
#include <cstdio>
#include <filesystem>
#include <fstream>
#include <random>
#include <thread>
namespace fs = std::filesystem;
using namespace std::chrono_literals;

static int failures = 0;
static void check(bool ok, std::string const& what) { std::printf("  %s %s\n", ok ? "ok  " : "FAIL", what.c_str()); std::fflush(stdout); if (!ok) ++failures; }

static lt::session_params settings() {
    lt::settings_pack p;
    p.set_str(lt::settings_pack::listen_interfaces, "127.0.0.1:0");
    for (int off : {lt::settings_pack::enable_dht, lt::settings_pack::enable_lsd, lt::settings_pack::enable_upnp, lt::settings_pack::enable_natpmp}) p.set_bool(off, false);
    p.set_bool(lt::settings_pack::allow_multiple_connections_per_ip, true);
    p.set_int(lt::settings_pack::in_enc_policy, lt::settings_pack::pe_forced);
    p.set_int(lt::settings_pack::out_enc_policy, lt::settings_pack::pe_forced);
    p.set_int(lt::settings_pack::allowed_enc_level, lt::settings_pack::pe_rc4);
    p.set_bool(lt::settings_pack::prefer_rc4, true);
    p.set_int(lt::settings_pack::mixed_mode_algorithm, lt::settings_pack::prefer_tcp);
    p.set_int(lt::settings_pack::alert_mask, lt::alert_category::error | lt::alert_category::status | lt::alert_category::storage);
    lt::session_params s(p);
    return s;
}
static bool until(double seconds, auto done) {
    for (auto end = std::chrono::steady_clock::now() + std::chrono::duration<double>(seconds); std::chrono::steady_clock::now() < end; std::this_thread::sleep_for(20ms)) if (done()) return true;
    return done();
}
static bool same(fs::path const& a, fs::path const& b) {
    std::ifstream x(a, std::ios::binary), y(b, std::ios::binary);
    std::vector<char> p(1 << 20), q(1 << 20);
    if (!x || !y || fs::file_size(a) != fs::file_size(b)) return false;
    while (x.read(p.data(), p.size()), y.read(q.data(), q.size()), x.gcount() > 0) if (x.gcount() != y.gcount() || !std::equal(p.begin(), p.begin() + x.gcount(), q.begin())) return false;
    return true;
}

int main() {
#if defined _M_ARM64 || defined __aarch64__
    char const* kind = "ARM64";
#else
    char const* kind = "x64";
#endif
    std::printf("libtorrent %s, %s, %s\n", lt::version(), OpenSSL_version(OPENSSL_VERSION), kind);
    fs::path root = fs::temp_directory_path() / ("greenroom_engine_" + std::to_string(std::random_device{}()));
    // A name with other letters and a space: Windows stores them differently
    fs::path folder = root / "seed" / fs::path(u8"Grün Room ü 音");
    fs::create_directories(folder); fs::create_directories(root / "down");
    {
        std::mt19937_64 random(7); std::vector<std::uint64_t> block(1 << 17);
        std::ofstream file(folder / "film.bin", std::ios::binary);
        for (int i = 0; i < 128; ++i) { for (auto& v : block) v = random(); file.write(reinterpret_cast<char*>(block.data()), block.size() * 8); }
        std::ofstream(folder / "note.txt") << "hello";
    }
    auto text = [](fs::path const& p) { auto s = p.u8string(); return std::string(s.begin(), s.end()); };
    auto start = std::chrono::steady_clock::now();
    auto seconds = [&] { return std::chrono::duration<double>(std::chrono::steady_clock::now() - start).count(); };
    lt::create_torrent maker(lt::list_files(text(folder)));
    maker.set_creator("GreenRoom test");
    lt::set_piece_hashes(maker, text(root / "seed"));
    std::vector<char> data; lt::bencode(std::back_inserter(data), maker.generate());
    std::printf("  hashing: %.0f MB/s\n", 128 / seconds());
    auto info = std::make_shared<lt::torrent_info>(data, lt::from_span);

    lt::session seeder(settings()), client(settings());
    lt::add_torrent_params a; a.ti = info; a.save_path = text(root / "seed");
    lt::torrent_handle s = seeder.add_torrent(a);
    check(until(30, [&] { return s.status().is_seeding; }), "the file is shared");
    a.save_path = text(root / "down");
    a.flags &= ~lt::torrent_flags::auto_managed; a.flags &= ~lt::torrent_flags::paused;
    lt::torrent_handle c = client.add_torrent(a);
    check(until(5, [&] { return c.status().state == lt::torrent_status::downloading; }), "the download starts");
    start = std::chrono::steady_clock::now();
    c.connect_peer({lt::make_address("127.0.0.1"), seeder.listen_port()});
    bool encrypted = false;
    bool done = until(60, [&] {
        std::vector<lt::peer_info> peers; c.get_peer_info(peers);
        for (auto const& p : peers) if (p.flags & lt::peer_info::rc4_encrypted) encrypted = true;
        return c.status().is_seeding;
    });
    check(done, "it finishes"); std::printf("  download: %.0f MB/s\n", 128 / seconds());
    check(encrypted, "encrypted (RC4)");
    c.save_resume_data();
    bool resume = false;
    until(10, [&] { std::vector<lt::alert*> all; client.pop_alerts(&all);
        for (auto* x : all) if (auto* r = lt::alert_cast<lt::save_resume_data_alert>(x)) { lt::error_code e; auto d = lt::write_resume_data_buf(r->params); lt::read_resume_data(d, e); resume = !e; }
        return resume; });
    check(resume, "progress can be saved");
    client.remove_torrent(c); seeder.remove_torrent(s);
    std::this_thread::sleep_for(500ms);
    check(same(folder / "film.bin", root / "down" / folder.filename() / "film.bin"), "the copy is identical, in a folder with special letters");
    std::error_code e; fs::remove_all(root, e);
    std::printf(failures ? "%d FAILED\n" : "all passed\n", failures);
    return failures != 0;
}
