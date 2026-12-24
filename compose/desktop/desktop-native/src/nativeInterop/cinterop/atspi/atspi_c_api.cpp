#include "atspi_internal.h"

using namespace kld_atspi;

extern "C" {

void *kld_atspi_window_create(const char *title, void *context, KldAtspiActionCallback callback) {
    ensure_accessibility_bus();
    auto window = std::make_unique<Window>();
    window->serial = next_window_serial++;
    window->path = std::string(accessible_prefix) + "/window_" + std::to_string(window->serial);
    window->title = safe(title);
    window->callback_context = context;
    window->callback = callback;
    Window *raw = window.get();
    windows.push_back(std::move(window));
    if (accessibility_bus) {
        Object object{ObjectKind::Window, raw, nullptr};
        emit_cache_signal("AddAccessible", object);
        emit_children_changed({ObjectKind::Application, nullptr, nullptr}, object, true);
        dbus_connection_flush(accessibility_bus);
    }
    return raw;
}

void kld_atspi_window_begin_update(
    void *raw, const char *title, int visible, int focused, int screen_x, int screen_y, int width, int height
) {
    Window *window = window_from_raw(raw);
    if (!window) return;
    window->title = safe(title);
    window->visible = visible != 0;
    window->focused = focused != 0;
    window->screen_x = screen_x;
    window->screen_y = screen_y;
    window->width = std::max(1, width);
    window->height = std::max(1, height);
    window->pending_nodes.clear();
}

int kld_atspi_window_add_node(
    void *raw, int32_t node_id, int32_t parent_id, uint32_t role, const char *name,
    const char *description, const char *accessible_id, const char *text, uint64_t states,
    int32_t x, int32_t y, int32_t width, int32_t height, int32_t selection_start, int32_t selection_end
) {
    Window *window = window_from_raw(raw);
    if (!window) return 0;
    Node node;
    node.id = node_id;
    node.parent_id = parent_id;
    node.role = role;
    node.path = window->path + (node_id < 0 ? "/node_n" : "/node_") + std::to_string(node_id < 0 ? -static_cast<int64_t>(node_id) : node_id);
    node.name = safe(name);
    node.description = safe(description);
    node.accessible_id = safe(accessible_id);
    node.text = safe(text);
    node.states = states;
    node.x = x;
    node.y = y;
    node.width = std::max(0, width);
    node.height = std::max(0, height);
    node.selection_start = std::max(0, selection_start);
    node.selection_end = std::max(node.selection_start, selection_end);
    window->pending_nodes[node_id] = std::move(node);
    return 1;
}

int kld_atspi_window_add_action(
    void *raw, int32_t node_id, int32_t action_id, const char *name,
    const char *description, const char *key_binding
) {
    Window *window = window_from_raw(raw);
    if (!window) return 0;
    auto found = window->pending_nodes.find(node_id);
    if (found == window->pending_nodes.end()) return 0;
    found->second.actions.push_back({action_id, safe(name), safe(description), safe(key_binding)});
    return 1;
}

int kld_atspi_window_set_value(
    void *raw, int32_t node_id, double minimum, double maximum, double current,
    double increment, int32_t action_id
) {
    Window *window = window_from_raw(raw);
    if (!window) return 0;
    auto found = window->pending_nodes.find(node_id);
    if (found == window->pending_nodes.end()) return 0;
    found->second.has_value = true;
    found->second.minimum = minimum;
    found->second.maximum = maximum;
    found->second.current = current;
    found->second.increment = increment;
    found->second.value_action_id = action_id;
    return 1;
}

int kld_atspi_window_set_collection(
    void *raw,
    int32_t node_id,
    int32_t row_count,
    int32_t column_count,
    int32_t row_index,
    int32_t row_span,
    int32_t column_index,
    int32_t column_span
) {
    Window *window = window_from_raw(raw);
    if (!window) return 0;
    auto found = window->pending_nodes.find(node_id);
    if (found == window->pending_nodes.end()) return 0;
    Node &node = found->second;
    node.has_collection = row_count >= 0 && column_count >= 0;
    node.row_count = row_count;
    node.column_count = column_count;
    node.has_collection_item = row_index >= 0 && column_index >= 0;
    node.row_index = row_index;
    node.row_span = std::max(0, row_span);
    node.column_index = column_index;
    node.column_span = std::max(0, column_span);
    return 1;
}

int kld_atspi_window_set_editable_actions(
    void *raw,
    int32_t node_id,
    int32_t set_text_action_id,
    int32_t insert_text_action_id,
    int32_t set_selection_action_id,
    int32_t copy_action_id,
    int32_t cut_action_id,
    int32_t paste_action_id
) {
    Window *window = window_from_raw(raw);
    if (!window) return 0;
    auto found = window->pending_nodes.find(node_id);
    if (found == window->pending_nodes.end()) return 0;
    Node &node = found->second;
    node.set_text_action_id = set_text_action_id;
    node.insert_text_action_id = insert_text_action_id;
    node.set_selection_action_id = set_selection_action_id;
    node.copy_action_id = copy_action_id;
    node.cut_action_id = cut_action_id;
    node.paste_action_id = paste_action_id;
    return 1;
}

void kld_atspi_window_commit_update(void *raw) {
    Window *window = window_from_raw(raw);
    if (!window) return;
    ensure_accessibility_bus();

    std::map<int32_t, Node> previous_nodes = std::move(window->nodes);
    std::vector<int32_t> previous_root_nodes = std::move(window->root_nodes);
    window->nodes = std::move(window->pending_nodes);
    window->pending_nodes.clear();
    window->root_nodes.clear();
    for (auto &[id, node] : window->nodes) node.children.clear();
    for (auto &[id, node] : window->nodes) {
        auto parent = window->nodes.find(node.parent_id);
        if (parent == window->nodes.end()) window->root_nodes.push_back(id);
        else parent->second.children.push_back(id);
    }

    if (!accessibility_bus) return;

    for (const auto &[id, previous] : previous_nodes) {
        const auto current = window->nodes.find(id);
        const int32_t previous_index =
            index_for_node(id, previous, previous_nodes, previous_root_nodes);
        const std::string previous_parent = parent_path_for_node(*window, previous, previous_nodes);
        if (current == window->nodes.end()) {
            emit_children_changed_path(previous_parent, previous.path, previous_index, false);
            emit_cache_signal("RemoveAccessible", {ObjectKind::Node, window, const_cast<Node *>(&previous)});
            continue;
        }

        Node &next = current->second;
        const int32_t next_index = index_for_node(id, next, window->nodes, window->root_nodes);
        const std::string next_parent = parent_path_for_node(*window, next, window->nodes);
        if (previous_parent != next_parent || previous_index != next_index) {
            emit_children_changed_path(previous_parent, previous.path, previous_index, false);
            emit_children_changed_path(next_parent, next.path, next_index, true);
        }
        if (previous.name != next.name) emit_property_string(next.path, "accessible-name", next.name);
        if (previous.description != next.description) {
            emit_property_string(next.path, "accessible-description", next.description);
        }
        if (previous.accessible_id != next.accessible_id) {
            emit_property_string(next.path, "accessible-id", next.accessible_id);
        }
        if (previous.role != next.role) emit_property_uint32(next.path, "accessible-role", next.role);
        emit_state_changes(next.path, previous.states, next.states);
        if (previous.x != next.x || previous.y != next.y || previous.width != next.width ||
            previous.height != next.height) {
            emit_bounds_changed(next.path, next);
        }
        if (previous.text != next.text) emit_text_replaced(next.path, previous.text, next.text);
        if (previous.selection_start != next.selection_start || previous.selection_end != next.selection_end) {
            emit_object_event(next.path, "TextSelectionChanged", "", 0, 0, "i", [&](DBusMessageIter *variant) {
                int32_t value = 0;
                dbus_message_iter_append_basic(variant, DBUS_TYPE_INT32, &value);
            });
            emit_caret_moved(next.path, next.selection_end);
        }
        if (previous.has_value && next.has_value && previous.current != next.current) {
            emit_property_double(next.path, "accessible-value", next.current);
        }
    }

    for (auto &[id, node] : window->nodes) {
        if (previous_nodes.find(id) != previous_nodes.end()) continue;
        emit_cache_signal("AddAccessible", {ObjectKind::Node, window, &node});
        emit_children_changed_path(
            parent_path_for_node(*window, node, window->nodes),
            node.path,
            index_for_node(id, node, window->nodes, window->root_nodes),
            true
        );
    }
    dbus_connection_flush(accessibility_bus);
}

void kld_atspi_window_destroy(void *raw) {
    Window *window = window_from_raw(raw);
    if (!window) return;
    if (accessibility_bus) {
        for (auto &[id, node] : window->nodes) emit_cache_signal("RemoveAccessible", {ObjectKind::Node, window, &node});
        Object object{ObjectKind::Window, window, nullptr};
        emit_children_changed({ObjectKind::Application, nullptr, nullptr}, object, false);
        emit_cache_signal("RemoveAccessible", object);
        dbus_connection_flush(accessibility_bus);
    }
    windows.erase(std::remove_if(windows.begin(), windows.end(), [window](const std::unique_ptr<Window> &candidate) {
        return candidate.get() == window;
    }), windows.end());
}

int kld_atspi_poll(void) {
    const bool was_connected = accessibility_bus != nullptr;
    if (!ensure_accessibility_bus()) return 0;
    if (!was_connected) {
        for (const auto &window : windows) {
            Object object{ObjectKind::Window, window.get(), nullptr};
            emit_cache_signal("AddAccessible", object);
            emit_children_changed({ObjectKind::Application, nullptr, nullptr}, object, true);
        }
        dbus_connection_flush(accessibility_bus);
    }
    dbus_connection_read_write(accessibility_bus, 0);
    while (dbus_connection_dispatch(accessibility_bus) == DBUS_DISPATCH_DATA_REMAINS) {}
    return was_connected ? 0 : 1;
}

int kld_atspi_is_connected(void) {
    return accessibility_bus ? 1 : 0;
}

void kld_atspi_shutdown(void) {
    windows.clear();
    application_id = 0;
    if (status_bus) {
        dbus_connection_close(status_bus);
        dbus_connection_unref(status_bus);
        status_bus = nullptr;
    }
    status_bus_initialized = false;
    accessibility_is_enabled = false;
    screen_reader_enabled = false;
    accessibility_status_enabled = false;
    next_status_poll = {};
    if (!accessibility_bus) return;
    dbus_connection_close(accessibility_bus);
    dbus_connection_unref(accessibility_bus);
    accessibility_bus = nullptr;
    unique_name.clear();
    accessibility_bus_address.clear();
    next_connection_attempt = {};
}

} // extern "C"
