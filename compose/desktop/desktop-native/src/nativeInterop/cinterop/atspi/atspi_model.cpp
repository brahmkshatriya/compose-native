#include "atspi_internal.h"

namespace kld_atspi {

DBusConnection *accessibility_bus = nullptr;
DBusConnection *status_bus = nullptr;
bool status_bus_initialized = false;
bool accessibility_is_enabled = false;
bool screen_reader_enabled = false;
bool accessibility_status_enabled = false;
std::chrono::steady_clock::time_point next_connection_attempt{};
std::chrono::steady_clock::time_point next_status_poll{};
std::string unique_name;
std::string accessibility_bus_address;
int32_t application_id = 0;
uint64_t next_window_serial = 1;
std::vector<std::unique_ptr<Window>> windows;

std::string safe(const char *value) { return value ? value : ""; }

uint64_t state_bit(uint32_t state) {
    return state < 64 ? (uint64_t{1} << state) : 0;
}

uint64_t application_states() {
    return state_bit(state_enabled) | state_bit(state_sensitive) | state_bit(state_showing) |
           state_bit(state_visible);
}

uint64_t window_states(const Window &window) {
    uint64_t states = state_bit(state_enabled) | state_bit(state_sensitive) |
                      state_bit(state_focusable) | state_bit(state_resizable);
    if (window.visible) states |= state_bit(state_showing) | state_bit(state_visible);
    if (window.focused) states |= state_bit(state_active) | state_bit(state_focused);
    return states;
}

const char *role_name(uint32_t role) {
    switch (role) {
        case 7: return "check box";
        case 11: return "combo box";
        case 16: return "dialog";
        case 23: return "frame";
        case 27: return "image";
        case 29: return "label";
        case 31: return "list";
        case 32: return "list item";
        case 37: return "page tab";
        case 39: return "panel";
        case 40: return "password text";
        case 42: return "progress bar";
        case 43: return "push button";
        case 44: return "radio button";
        case 49: return "scroll pane";
        case 51: return "slider";
        case 55: return "table";
        case 56: return "table cell";
        case 61: return "text";
        case 67: return "unknown";
        case 69: return "window";
        case 75: return "application";
        case 79: return "entry";
        case 83: return "heading";
        case 99: return "grouping";
        case 130: return "switch";
        default: return "unknown";
    }
}

Window *window_from_raw(void *raw) { return static_cast<Window *>(raw); }

Window *find_window_by_path(const std::string &path) {
    for (auto &window : windows) {
        if (window->path == path || path.rfind(window->path + "/", 0) == 0) return window.get();
    }
    return nullptr;
}

Object find_object(const char *raw_path) {
    const std::string path = safe(raw_path);
    if (path == root_path) return {ObjectKind::Application, nullptr, nullptr};
    Window *window = find_window_by_path(path);
    if (!window) return {};
    if (path == window->path) return {ObjectKind::Window, window, nullptr};
    for (auto &[id, node] : window->nodes) {
        if (node.path == path) return {ObjectKind::Node, window, &node};
    }
    return {};
}

std::string object_path(const Object &object) {
    switch (object.kind) {
        case ObjectKind::Application: return root_path;
        case ObjectKind::Window: return object.window ? object.window->path : null_path;
        case ObjectKind::Node: return object.node ? object.node->path : null_path;
        default: return null_path;
    }
}

std::string object_name(const Object &object) {
    switch (object.kind) {
        case ObjectKind::Application:
            return windows.empty() ? "Compose" : windows.front()->title;
        case ObjectKind::Window: return object.window->title;
        case ObjectKind::Node: return object.node->name;
        default: return "";
    }
}

std::string object_description(const Object &object) {
    return object.kind == ObjectKind::Node && object.node ? object.node->description : "";
}

std::string object_accessible_id(const Object &object) {
    if (object.kind == ObjectKind::Application) return "compose-application";
    if (object.kind == ObjectKind::Window && object.window) {
        return "compose-window-" + std::to_string(object.window->serial);
    }
    return object.node ? object.node->accessible_id : "";
}

uint32_t object_role(const Object &object) {
    switch (object.kind) {
        case ObjectKind::Application: return role_application;
        case ObjectKind::Window: return role_frame;
        case ObjectKind::Node: return object.node ? object.node->role : role_unknown;
        default: return role_unknown;
    }
}

uint64_t object_states(const Object &object) {
    switch (object.kind) {
        case ObjectKind::Application: return application_states();
        case ObjectKind::Window: return object.window ? window_states(*object.window) : 0;
        case ObjectKind::Node: return object.node ? object.node->states : 0;
        default: return 0;
    }
}

std::vector<Object> object_children(const Object &object) {
    std::vector<Object> result;
    if (object.kind == ObjectKind::Application) {
        for (auto &window : windows) result.push_back({ObjectKind::Window, window.get(), nullptr});
    } else if (object.kind == ObjectKind::Window && object.window) {
        for (int32_t id : object.window->root_nodes) {
            auto found = object.window->nodes.find(id);
            if (found != object.window->nodes.end()) {
                result.push_back({ObjectKind::Node, object.window, &found->second});
            }
        }
    } else if (object.kind == ObjectKind::Node && object.window && object.node) {
        for (int32_t id : object.node->children) {
            auto found = object.window->nodes.find(id);
            if (found != object.window->nodes.end()) {
                result.push_back({ObjectKind::Node, object.window, &found->second});
            }
        }
    }
    return result;
}

Object object_parent(const Object &object) {
    if (object.kind == ObjectKind::Application) return {};
    if (object.kind == ObjectKind::Window) return {ObjectKind::Application, nullptr, nullptr};
    if (object.kind == ObjectKind::Node && object.window && object.node) {
        auto found = object.window->nodes.find(object.node->parent_id);
        if (found != object.window->nodes.end()) {
            return {ObjectKind::Node, object.window, &found->second};
        }
        return {ObjectKind::Window, object.window, nullptr};
    }
    return {};
}

int32_t object_index_in_parent(const Object &object) {
    if (object.kind == ObjectKind::Application) return -1;
    const Object parent = object_parent(object);
    const auto siblings = object_children(parent);
    const std::string path = object_path(object);
    for (size_t index = 0; index < siblings.size(); ++index) {
        if (object_path(siblings[index]) == path) return static_cast<int32_t>(index);
    }
    return -1;
}

bool node_has_state(const Node &node, uint32_t state) {
    return (node.states & state_bit(state)) != 0;
}

bool node_is_editable(const Node &node) {
    return node.set_text_action_id >= 0 || node.insert_text_action_id >= 0 ||
           node.copy_action_id >= 0 || node.cut_action_id >= 0 || node.paste_action_id >= 0;
}

std::vector<Object> selected_children(const Object &object) {
    std::vector<Object> result;
    for (const Object &child : object_children(object)) {
        if (child.node && node_has_state(*child.node, state_selected)) result.push_back(child);
    }
    return result;
}

bool supports_selection(const Object &object) {
    for (const Object &child : object_children(object)) {
        if (child.node && node_has_state(*child.node, state_selectable)) return true;
    }
    return false;
}

Object table_for_cell(const Object &object) {
    Object candidate = object_parent(object);
    while (candidate.kind == ObjectKind::Node) {
        if (candidate.node && candidate.node->has_collection) return candidate;
        candidate = object_parent(candidate);
    }
    return {};
}

Object table_cell_at(const Object &table, int32_t row, int32_t column) {
    for (const Object &child : object_children(table)) {
        if (!child.node || !child.node->has_collection_item) continue;
        const Node &cell = *child.node;
        if (row >= cell.row_index && row < cell.row_index + cell.row_span &&
            column >= cell.column_index && column < cell.column_index + cell.column_span) {
            return child;
        }
    }
    return {};
}

int32_t table_cell_index_at(const Object &table, int32_t row, int32_t column) {
    const auto children = object_children(table);
    for (size_t index = 0; index < children.size(); ++index) {
        const Object &child = children[index];
        if (!child.node || !child.node->has_collection_item) continue;
        const Node &cell = *child.node;
        if (row >= cell.row_index && row < cell.row_index + cell.row_span &&
            column >= cell.column_index && column < cell.column_index + cell.column_span) {
            return static_cast<int32_t>(index);
        }
    }
    return -1;
}

const Action *action_named(const Node &node, const char *name) {
    for (const Action &action : node.actions) if (action.name == name) return &action;
    return nullptr;
}

int invoke_callback(
    const Object &object,
    int32_t action_id,
    double numeric_value,
    const char *text_value,
    int32_t selection_start,
    int32_t selection_end
) {
    return object.window && object.node && object.window->callback && action_id >= 0
        ? object.window->callback(
            object.window->callback_context,
            object.node->id,
            action_id,
            numeric_value,
            text_value,
            selection_start,
            selection_end
        )
        : 0;
}

std::vector<std::string> object_interfaces(const Object &object) {
    std::vector<std::string> result{accessible_interface};
    if (object.kind == ObjectKind::Application) result.push_back(application_interface);
    if (object.kind == ObjectKind::Window || object.kind == ObjectKind::Node) {
        result.push_back(component_interface);
    }
    if (object.kind == ObjectKind::Node && object.node) {
        if (!object.node->actions.empty()) result.push_back(action_interface);
        if (!object.node->text.empty() || node_is_editable(*object.node)) result.push_back(text_interface);
        if (node_is_editable(*object.node)) result.push_back(editable_text_interface);
        if (object.node->role == role_image) result.push_back(image_interface);
        if (supports_selection(object)) result.push_back(selection_interface);
        if (object.node->has_collection) result.push_back(table_interface);
        if (object.node->has_collection_item) result.push_back(table_cell_interface);
        if (object.node->has_value) result.push_back(value_interface);
    }
    return result;
}

std::string parent_path_for_node(
    const Window &window,
    const Node &node,
    const std::map<int32_t, Node> &nodes
) {
    const auto parent = nodes.find(node.parent_id);
    return parent == nodes.end() ? window.path : parent->second.path;
}

int32_t index_for_node(
    int32_t node_id,
    const Node &node,
    const std::map<int32_t, Node> &nodes,
    const std::vector<int32_t> &root_nodes
) {
    const auto parent = nodes.find(node.parent_id);
    const std::vector<int32_t> &siblings = parent == nodes.end() ? root_nodes : parent->second.children;
    const auto found = std::find(siblings.begin(), siblings.end(), node_id);
    return found == siblings.end() ? -1 : static_cast<int32_t>(found - siblings.begin());
}

void append_reference(DBusMessageIter *iter, const std::string &name, const std::string &path) {
    DBusMessageIter structure;
    dbus_message_iter_open_container(iter, DBUS_TYPE_STRUCT, nullptr, &structure);
    const char *bus_name = name.c_str();
    const char *object_path_value = path.c_str();
    dbus_message_iter_append_basic(&structure, DBUS_TYPE_STRING, &bus_name);
    dbus_message_iter_append_basic(&structure, DBUS_TYPE_OBJECT_PATH, &object_path_value);
    dbus_message_iter_close_container(iter, &structure);
}

void append_object_reference(DBusMessageIter *iter, const Object &object) {
    if (object.kind == ObjectKind::Missing) {
        append_reference(iter, "", null_path);
    } else {
        append_reference(iter, unique_name, object_path(object));
    }
}

void append_string_array(DBusMessageIter *iter, const std::vector<std::string> &values) {
    DBusMessageIter array;
    dbus_message_iter_open_container(iter, DBUS_TYPE_ARRAY, "s", &array);
    for (const std::string &value : values) {
        const char *text = value.c_str();
        dbus_message_iter_append_basic(&array, DBUS_TYPE_STRING, &text);
    }
    dbus_message_iter_close_container(iter, &array);
}

void append_object_array(DBusMessageIter *iter, const std::vector<Object> &objects) {
    DBusMessageIter array;
    dbus_message_iter_open_container(iter, DBUS_TYPE_ARRAY, "(so)", &array);
    for (const Object &object : objects) append_object_reference(&array, object);
    dbus_message_iter_close_container(iter, &array);
}

void append_int_array(DBusMessageIter *iter, const std::vector<int32_t> &values) {
    DBusMessageIter array;
    dbus_message_iter_open_container(iter, DBUS_TYPE_ARRAY, "i", &array);
    for (int32_t value : values) dbus_message_iter_append_basic(&array, DBUS_TYPE_INT32, &value);
    dbus_message_iter_close_container(iter, &array);
}

void append_state_array(DBusMessageIter *iter, uint64_t states) {
    DBusMessageIter array;
    dbus_message_iter_open_container(iter, DBUS_TYPE_ARRAY, "u", &array);
    uint32_t lower = static_cast<uint32_t>(states & 0xffffffffu);
    uint32_t upper = static_cast<uint32_t>(states >> 32u);
    dbus_message_iter_append_basic(&array, DBUS_TYPE_UINT32, &lower);
    dbus_message_iter_append_basic(&array, DBUS_TYPE_UINT32, &upper);
    dbus_message_iter_close_container(iter, &array);
}

void append_empty_relations(DBusMessageIter *iter) {
    DBusMessageIter array;
    dbus_message_iter_open_container(iter, DBUS_TYPE_ARRAY, "(ua(so))", &array);
    dbus_message_iter_close_container(iter, &array);
}

void append_attributes(DBusMessageIter *iter, const Object &object) {
    DBusMessageIter array;
    dbus_message_iter_open_container(iter, DBUS_TYPE_ARRAY, "{ss}", &array);
    const std::vector<std::pair<std::string, std::string>> attributes = {
        {"toolkit", "Compose"},
        {"accessible-id", object_accessible_id(object)},
    };
    for (const auto &[key_value, value_value] : attributes) {
        if (value_value.empty()) continue;
        DBusMessageIter entry;
        dbus_message_iter_open_container(&array, DBUS_TYPE_DICT_ENTRY, nullptr, &entry);
        const char *key = key_value.c_str();
        const char *value = value_value.c_str();
        dbus_message_iter_append_basic(&entry, DBUS_TYPE_STRING, &key);
        dbus_message_iter_append_basic(&entry, DBUS_TYPE_STRING, &value);
        dbus_message_iter_close_container(&array, &entry);
    }
    dbus_message_iter_close_container(iter, &array);
}

DBusMessage *new_reply(DBusMessage *message) { return dbus_message_new_method_return(message); }

DBusMessage *new_error(DBusMessage *message, const char *name, const char *detail) {
    return dbus_message_new_error(message, name, detail);
}

void send_reply(DBusMessage *reply) {
    if (!reply || !accessibility_bus) return;
    dbus_uint32_t serial = 0;
    dbus_connection_send(accessibility_bus, reply, &serial);
    dbus_message_unref(reply);
}

DBusMessage *string_reply(DBusMessage *message, const std::string &value) {
    const char *text = value.c_str();
    return basic_reply(message, DBUS_TYPE_STRING, text);
}

DBusMessage *reference_reply(DBusMessage *message, const Object &object) {
    DBusMessage *reply = new_reply(message);
    DBusMessageIter iter;
    dbus_message_iter_init_append(reply, &iter);
    append_object_reference(&iter, object);
    return reply;
}


}  // namespace kld_atspi
