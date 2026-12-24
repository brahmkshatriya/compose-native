#pragma once

#include "linux_atspi.h"

#include <dbus/dbus.h>

#include <algorithm>
#include <chrono>
#include <clocale>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <functional>
#include <map>
#include <memory>
#include <set>
#include <string>
#include <utility>
#include <vector>

namespace kld_atspi {

constexpr const char *a11y_bus_service = "org.a11y.Bus";
constexpr const char *a11y_bus_path = "/org/a11y/bus";
constexpr const char *a11y_bus_interface = "org.a11y.Bus";
constexpr const char *a11y_status_interface = "org.a11y.Status";
constexpr const char *registry_service = "org.a11y.atspi.Registry";
constexpr const char *registry_path = "/org/a11y/atspi/accessible/root";
constexpr const char *socket_interface = "org.a11y.atspi.Socket";
constexpr const char *accessible_interface = "org.a11y.atspi.Accessible";
constexpr const char *application_interface = "org.a11y.atspi.Application";
constexpr const char *component_interface = "org.a11y.atspi.Component";
constexpr const char *action_interface = "org.a11y.atspi.Action";
constexpr const char *text_interface = "org.a11y.atspi.Text";
constexpr const char *editable_text_interface = "org.a11y.atspi.EditableText";
constexpr const char *image_interface = "org.a11y.atspi.Image";
constexpr const char *selection_interface = "org.a11y.atspi.Selection";
constexpr const char *table_interface = "org.a11y.atspi.Table";
constexpr const char *table_cell_interface = "org.a11y.atspi.TableCell";
constexpr const char *value_interface = "org.a11y.atspi.Value";
constexpr const char *cache_interface = "org.a11y.atspi.Cache";
constexpr const char *object_event_interface = "org.a11y.atspi.Event.Object";
constexpr const char *properties_interface = "org.freedesktop.DBus.Properties";
constexpr const char *introspectable_interface = "org.freedesktop.DBus.Introspectable";
constexpr const char *peer_interface = "org.freedesktop.DBus.Peer";
constexpr const char *root_path = "/org/a11y/atspi/accessible/root";
constexpr const char *accessible_prefix = "/org/a11y/atspi/accessible";
constexpr const char *cache_path = "/org/a11y/atspi/cache";
constexpr const char *null_path = "/org/a11y/atspi/null";
constexpr uint32_t interface_version = 1;

/* AT-SPI public ABI role values used by the Compose mapping. */
constexpr uint32_t role_application = 75;
constexpr uint32_t role_frame = 23;
constexpr uint32_t role_unknown = 67;

/* AT-SPI state values are encoded as bits in an array of uint32 values. */
constexpr uint32_t state_active = 1;
constexpr uint32_t state_enabled = 8;
constexpr uint32_t state_focusable = 11;
constexpr uint32_t state_focused = 12;
constexpr uint32_t state_resizable = 21;
constexpr uint32_t state_sensitive = 24;
constexpr uint32_t state_showing = 25;
constexpr uint32_t state_visible = 30;
constexpr uint32_t state_selectable = 22;
constexpr uint32_t state_selected = 23;
constexpr uint32_t role_image = 27;

struct Action {
    int32_t callback_id = -1;
    std::string name;
    std::string description;
    std::string key_binding;
};

struct Node {
    int32_t id = 0;
    int32_t parent_id = -1;
    uint32_t role = role_unknown;
    std::string path;
    std::string name;
    std::string description;
    std::string accessible_id;
    std::string text;
    uint64_t states = 0;
    int32_t x = 0;
    int32_t y = 0;
    int32_t width = 0;
    int32_t height = 0;
    int32_t selection_start = 0;
    int32_t selection_end = 0;
    std::vector<int32_t> children;
    std::vector<Action> actions;
    bool has_value = false;
    double minimum = 0.0;
    double maximum = 0.0;
    double current = 0.0;
    double increment = 0.0;
    int32_t value_action_id = -1;
    bool has_collection = false;
    int32_t row_count = -1;
    int32_t column_count = -1;
    bool has_collection_item = false;
    int32_t row_index = -1;
    int32_t row_span = 0;
    int32_t column_index = -1;
    int32_t column_span = 0;
    int32_t set_text_action_id = -1;
    int32_t insert_text_action_id = -1;
    int32_t set_selection_action_id = -1;
    int32_t copy_action_id = -1;
    int32_t cut_action_id = -1;
    int32_t paste_action_id = -1;
};

struct Window {
    uint64_t serial = 0;
    std::string path;
    std::string title;
    bool visible = true;
    bool focused = false;
    int32_t screen_x = 0;
    int32_t screen_y = 0;
    int32_t width = 1;
    int32_t height = 1;
    void *callback_context = nullptr;
    KldAtspiActionCallback callback = nullptr;
    std::map<int32_t, Node> nodes;
    std::map<int32_t, Node> pending_nodes;
    std::vector<int32_t> root_nodes;
};

enum class ObjectKind { Missing, Application, Window, Node };

struct Object {
    ObjectKind kind = ObjectKind::Missing;
    Window *window = nullptr;
    Node *node = nullptr;
};


extern DBusConnection *accessibility_bus;
extern DBusConnection *status_bus;
extern bool status_bus_initialized;
extern bool accessibility_is_enabled;
extern bool screen_reader_enabled;
extern bool accessibility_status_enabled;
extern std::chrono::steady_clock::time_point next_connection_attempt;
extern std::chrono::steady_clock::time_point next_status_poll;
extern std::string unique_name;
extern std::string accessibility_bus_address;
extern int32_t application_id;
extern uint64_t next_window_serial;
extern std::vector<std::unique_ptr<Window>> windows;
extern DBusObjectPathVTable object_vtable;
extern const char *introspection_xml;

// Model & D-Bus marshaling (atspi_model.cpp)
std::string safe(const char *value);
uint64_t state_bit(uint32_t state);
uint64_t application_states();
uint64_t window_states(const Window &window);
const char *role_name(uint32_t role);
Window *window_from_raw(void *raw);
Window *find_window_by_path(const std::string &path);
Object find_object(const char *raw_path);
std::string object_path(const Object &object);
std::string object_name(const Object &object);
std::string object_description(const Object &object);
std::string object_accessible_id(const Object &object);
uint32_t object_role(const Object &object);
uint64_t object_states(const Object &object);
std::vector<Object> object_children(const Object &object);
Object object_parent(const Object &object);
int32_t object_index_in_parent(const Object &object);
bool node_has_state(const Node &node, uint32_t state);
bool node_is_editable(const Node &node);
std::vector<Object> selected_children(const Object &object);
bool supports_selection(const Object &object);
Object table_for_cell(const Object &object);
Object table_cell_at(const Object &table, int32_t row, int32_t column);
int32_t table_cell_index_at(const Object &table, int32_t row, int32_t column);
const Action *action_named(const Node &node, const char *name);
int invoke_callback(
    const Object &object,
    int32_t action_id,
    double numeric_value = 0.0,
    const char *text_value = nullptr,
    int32_t selection_start = 0,
    int32_t selection_end = 0
);
std::vector<std::string> object_interfaces(const Object &object);
std::string parent_path_for_node(
    const Window &window,
    const Node &node,
    const std::map<int32_t, Node> &nodes
);
int32_t index_for_node(
    int32_t node_id,
    const Node &node,
    const std::map<int32_t, Node> &nodes,
    const std::vector<int32_t> &root_nodes
);
void append_reference(DBusMessageIter *iter, const std::string &name, const std::string &path);
void append_object_reference(DBusMessageIter *iter, const Object &object);
void append_string_array(DBusMessageIter *iter, const std::vector<std::string> &values);
void append_object_array(DBusMessageIter *iter, const std::vector<Object> &objects);
void append_int_array(DBusMessageIter *iter, const std::vector<int32_t> &values);
void append_state_array(DBusMessageIter *iter, uint64_t states);
void append_empty_relations(DBusMessageIter *iter);
void append_attributes(DBusMessageIter *iter, const Object &object);
DBusMessage *new_reply(DBusMessage *message);
DBusMessage *new_error(DBusMessage *message, const char *name, const char *detail);
void send_reply(DBusMessage *reply);
template <typename T>
DBusMessage *basic_reply(DBusMessage *message, int type, T value) {
    DBusMessage *reply = new_reply(message);
    if (reply) {
        dbus_message_append_args(reply, type, &value, DBUS_TYPE_INVALID);
    }
    return reply;
}
DBusMessage *string_reply(DBusMessage *message, const std::string &value);
DBusMessage *reference_reply(DBusMessage *message, const Object &object);

// Core D-Bus interfaces (atspi_core_interfaces.cpp)
DBusMessage *handle_properties(DBusMessage *message, const Object &object);
DBusMessage *handle_accessible(DBusMessage *message, const Object &object);
void object_rect(const Object &object, int coord_type, int32_t &x, int32_t &y, int32_t &width, int32_t &height);
DBusMessage *handle_component(DBusMessage *message, const Object &object);
DBusMessage *handle_action(DBusMessage *message, const Object &object);

// Text, Image, Selection, Table, Value, Application interfaces (atspi_text_table_interfaces.cpp)
DBusMessage *handle_text(DBusMessage *message, const Object &object);
DBusMessage *handle_editable_text(DBusMessage *message, const Object &object);
DBusMessage *handle_image(DBusMessage *message, const Object &object);
DBusMessage *handle_selection(DBusMessage *message, const Object &object);
DBusMessage *handle_table(DBusMessage *message, const Object &object);
DBusMessage *handle_table_cell(DBusMessage *message, const Object &object);
DBusMessage *handle_value(DBusMessage *message, const Object &object);
DBusMessage *handle_application(DBusMessage *message, const Object &object);

// Bus lifecycle, cache, dispatch & events (atspi_bus.cpp)
DBusMessage *handle_cache(DBusMessage *message);
DBusHandlerResult message_handler(DBusConnection *, DBusMessage *message, void *);
bool ensure_accessibility_bus();
void emit_cache_signal(const char *member, const Object &object);
void emit_object_event(
    const std::string &path,
    const char *member,
    const char *detail,
    int32_t detail1,
    int32_t detail2,
    const char *variant_signature,
    const std::function<void(DBusMessageIter *)> &append_variant
);
void emit_children_changed_path(const std::string &parent_path, const std::string &child_path, int32_t index, bool added);
void emit_children_changed(const Object &parent, const Object &child, bool added);
void emit_property_string(const std::string &path, const char *property, const std::string &value);
void emit_property_uint32(const std::string &path, const char *property, uint32_t value);
void emit_property_double(const std::string &path, const char *property, double value);
void emit_state_changes(const std::string &path, uint64_t before, uint64_t after);
void emit_bounds_changed(const std::string &path, const Node &node);
void emit_text_replaced(const std::string &path, const std::string &before, const std::string &after);
void emit_caret_moved(const std::string &path, int32_t position);

}  // namespace kld_atspi
