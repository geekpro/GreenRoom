/*
 * Copyright (C) 2016-2025 Yaroslav Pronin <proninyaroslav@mail.ru>
 *
 * This file is part of LibreTorrent.
 *
 * LibreTorrent is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * LibreTorrent is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with LibreTorrent.  If not, see <http://www.gnu.org/licenses/>.
 */

package org.proninyaroslav.libretorrent.ui.home;

import android.content.res.ColorStateList;
import android.text.TextUtils;
import android.text.format.Formatter;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.LayoutRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.AccessibilityDelegateCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.checkbox.MaterialCheckBox;


import org.proninyaroslav.libretorrent.R;
import org.proninyaroslav.libretorrent.core.model.data.TorrentInfo;
import org.proninyaroslav.libretorrent.core.model.data.TorrentStateCode;
import org.proninyaroslav.libretorrent.ui.customviews.SegmentedProgressView;
import org.proninyaroslav.libretorrent.ui.customviews.TorrentStatusLine;

import java.util.List;
import java.util.Objects;

/*
 * Torrent tiles. All three sizes use the same view ids, a size only changes the layout.
 */

public class TorrentListAdapter extends ListAdapter<TorrentListItem, TorrentListAdapter.ViewHolder> {
    /* Partial updates: only the changed part of a tile is redrawn */
    private static final Object PAYLOAD_INFO = new Object();
    private static final Object PAYLOAD_SELECTION = new Object();

    private final ClickListener listener;
    @LayoutRes
    private int tileLayout = R.layout.item_torrent_list;
    @Nullable
    private String openTorrentId;

    public TorrentListAdapter(@NonNull ClickListener listener) {
        super(diffCallback);

        this.listener = listener;
    }

    /*
     * Returns true if the size was changed
     */

    public boolean setTileSize(@NonNull String size) {
        int layout = switch (size) {
            case "compact" -> R.layout.item_torrent_list_compact;
            case "half" -> R.layout.item_torrent_list_half;
            default -> R.layout.item_torrent_list;
        };
        if (layout == tileLayout) {
            return false;
        }
        tileLayout = layout;
        notifyDataSetChanged();
        return true;
    }

    public void onSelectionChanged() {
        notifyItemRangeChanged(0, getItemCount(), PAYLOAD_SELECTION);
    }

    public void markAsOpen(@Nullable String torrentId) {
        if (Objects.equals(openTorrentId, torrentId)) {
            return;
        }
        openTorrentId = torrentId;
        notifyItemRangeChanged(0, getItemCount(), PAYLOAD_INFO);
    }

    @Override
    public int getItemViewType(int position) {
        return tileLayout;
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new ViewHolder(LayoutInflater.from(parent.getContext()).inflate(viewType, parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        var item = getItem(position);
        holder.bindSelection(item, listener);
        holder.bind(item, item.torrentId.equals(openTorrentId), listener);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position, @NonNull List<Object> payloads) {
        if (payloads.size() == 1 && payloads.get(0) == PAYLOAD_SELECTION) {
            holder.bindSelection(getItem(position), listener);
        } else {
            onBindViewHolder(holder, position);
        }
    }

    public static class ViewHolder extends RecyclerView.ViewHolder {
        private final MaterialCardView card;
        private final MaterialCheckBox select;
        private final MaterialButton pauseButton;
        private final SegmentedProgressView progress;
        private final TextView name;
        private final TorrentStatusLine status;
        private final TextView error;
        private final ColorStateList cardBackground;
        private final int openBackground;

        ViewHolder(@NonNull View view) {
            super(view);

            card = view.findViewById(R.id.card);
            select = view.findViewById(R.id.select);
            pauseButton = view.findViewById(R.id.pause_button);
            progress = view.findViewById(R.id.progress);
            name = view.findViewById(R.id.name);
            error = view.findViewById(R.id.error);
            status = view.findViewById(R.id.status_line);
            /*
             * A card trims all it shows to its round outline. Nothing here needs that, and a Galaxy
             * Tab S2 (Android 11) now and then loses whatever has to be trimmed: the highlight
             */
            card.setClipToOutline(false);
            cardBackground = card.getCardBackgroundColor();
            openBackground = view.getContext().getColor(R.color.torrent_highlight);

            /*
             * The pause/resume icon relies on the button being checkable, but that
             * also makes TalkBack announce it as "checked"/"not checked" instead of
             * reading the (state-dependent) contentDescription. Hide the checkable
             * state from accessibility while keeping it for the icon animation.
             */
            ViewCompat.setAccessibilityDelegate(pauseButton, new AccessibilityDelegateCompat() {
                @Override
                public void onInitializeAccessibilityNodeInfo(@NonNull View host,
                                                              @NonNull AccessibilityNodeInfoCompat info) {
                    super.onInitializeAccessibilityNodeInfo(host, info);
                    info.setCheckable(false);
                }
            });
        }

        void bindSelection(@NonNull TorrentListItem item, @NonNull ClickListener listener) {
            select.setOnCheckedChangeListener(null);
            select.setChecked(listener.isItemSelected(item));
            select.setOnCheckedChangeListener((v, checked) -> listener.onItemSelected(item, checked));
        }

        void bind(@NonNull TorrentListItem item, boolean isOpened, @NonNull ClickListener listener) {
            var context = itemView.getContext();

            card.setOnClickListener((v) -> listener.onItemClicked(item));
            card.setCardBackgroundColor(isOpened ? ColorStateList.valueOf(openBackground) : cardBackground);

            boolean isPaused = item.isPaused();
            if (pauseButton.isChecked() == isPaused) {
                pauseButton.setChecked(!isPaused);
            }
            setDescription(pauseButton, context.getString(
                    isPaused ? R.string.resume_torrent : R.string.pause_torrent));
            pauseButton.setOnClickListener((v) -> {
                /* The icon changes together with the real state */
                pauseButton.setChecked(!isPaused);
                listener.onItemPauseClicked(item);
            });

            setText(name, item.name);
            setDescription(select, context.getString(R.string.tile_select, item.name));

            progress.setProgress(getProgressMode(item),
                    item.totalBytes <= 0 ? 0 : (double) item.receivedBytes / item.totalBytes);

            status.setTexts(getState(item), getNote(item), getNumbers(item), context.getString(R.string.tile_speeds,
                    Formatter.formatShortFileSize(context, item.downloadSpeed),
                    Formatter.formatShortFileSize(context, item.uploadSpeed)));

            if (item.error == null) {
                error.setVisibility(View.GONE);
            } else {
                setText(error, context.getString(R.string.error_template, item.error));
                error.setVisibility(View.VISIBLE);
            }
        }

        private static SegmentedProgressView.Mode getProgressMode(TorrentListItem item) {
            if (item.isCompleted()) {
                return SegmentedProgressView.Mode.COMPLETE;
            }
            if (item.stalled) {
                return SegmentedProgressView.Mode.IDLE;
            }
            return switch (item.stateCode) {
                case DOWNLOADING_METADATA -> SegmentedProgressView.Mode.SEARCHING;
                case CHECKING -> item.waitingForCheck
                        ? SegmentedProgressView.Mode.IDLE
                        : SegmentedProgressView.Mode.ACTIVE;
                case DOWNLOADING -> item.downloadSpeed > 0
                        ? SegmentedProgressView.Mode.ACTIVE
                        : SegmentedProgressView.Mode.WAITING;
                default -> SegmentedProgressView.Mode.IDLE;
            };
        }

        /*
         * The state in words, and how far it is
         */

        private String getState(TorrentListItem item) {
            int res = switch (item.stateCode) {
                case DOWNLOADING -> item.stalled
                        ? R.string.torrent_status_stalled
                        : R.string.torrent_status_downloading;
                case SEEDING -> R.string.torrent_status_seeding;
                case PAUSED, FINISHED -> R.string.torrent_status_paused;
                case CHECKING -> R.string.torrent_status_checking;
                case DOWNLOADING_METADATA -> R.string.torrent_status_downloading_metadata;
                case QUEUED -> R.string.torrent_status_queued;
                case STOPPED -> item.error == null
                        ? R.string.torrent_status_loading
                        : R.string.torrent_status_stopped;
                default -> R.string.torrent_status_loading;
            };
            String state = itemView.getContext().getString(res);
            return item.totalBytes <= 0
                    ? state
                    : itemView.getContext().getString(R.string.tile_state, state, item.progress);
        }

        /*
         * What a check waits for, or what the search for peers has found
         */

        private String getNote(TorrentListItem item) {
            var context = itemView.getContext();
            if (item.waitingForCheck) {
                return context.getString(R.string.torrent_status_checking_later);
            }
            return switch (item.peerSearch) {
                case SEARCHING -> context.getString(R.string.peer_search_running);
                /* Found are those a tracker named. Many of them can't be reached or have left */
                case PEERS_FOUND -> {
                    int found = Math.max(item.totalPeers, item.peers);
                    String text = context.getResources()
                            .getQuantityString(R.plurals.peer_search_found, found, found);
                    yield text + ", " + (item.peers > 0
                            ? context.getString(R.string.peer_search_connected, item.peers)
                            : context.getString(R.string.peer_search_none_connected));
                }
                case NO_PEERS -> context.getString(R.string.peer_search_nobody);
                case NO_ANSWER -> context.getString(R.string.peer_search_no_answer);
                case NONE -> "";
            };
        }

        /*
         * How much of how much, how long it still takes, and the connected peers
         */

        private String getNumbers(TorrentListItem item) {
            String amount = getAmount(item);
            boolean isActive = switch (item.stateCode) {
                case DOWNLOADING, DOWNLOADING_METADATA, SEEDING -> true;
                default -> false;
            };
            /* The result of a search says it already */
            if (!isActive || item.peerSearch == TorrentInfo.PeerSearch.PEERS_FOUND) {
                return amount;
            }
            String peers = itemView.getContext().getResources()
                    .getQuantityString(R.plurals.tile_peers, item.peers, item.peers);
            /* Not torn apart at the end of a line */
            peers = peers.replace(' ', '\u00A0');
            return amount.isEmpty() ? peers : amount + ", " + peers;
        }

        private String getAmount(TorrentListItem item) {
            if (item.totalBytes <= 0) {
                return "";
            }
            var context = itemView.getContext();
            String total = Formatter.formatFileSize(context, item.totalBytes);
            String received = item.isCompleted()
                    ? total
                    : Formatter.formatFileSize(context, item.receivedBytes);
            String numbers = context.getString(R.string.tile_numbers, received, total);
            boolean hasEta = item.stateCode == TorrentStateCode.DOWNLOADING
                    && !item.stalled
                    && item.ETA > 0
                    && item.ETA < TorrentInfo.MAX_ETA;
            return hasEta ? numbers + ", " + formatEta(item.ETA) : numbers;
        }

        private String formatEta(long seconds) {
            var context = itemView.getContext();
            long hours = seconds / 3600;
            long minutes = seconds / 60 % 60;
            if (seconds < 60) {
                return context.getString(R.string.tile_eta_seconds, seconds);
            }
            return hours > 0
                    ? context.getString(R.string.tile_eta_hours, hours, minutes, seconds % 60)
                    : context.getString(R.string.tile_eta, minutes, seconds % 60);
        }

        /* Setting a text makes Android measure and draw the view again, even if it is the same */
        private static void setText(TextView view, String text) {
            if (!TextUtils.equals(view.getText(), text)) {
                view.setText(text);
            }
        }

        private static void setDescription(View view, String text) {
            if (!TextUtils.equals(view.getContentDescription(), text)) {
                view.setContentDescription(text);
            }
        }
    }

    public interface ClickListener {
        void onItemClicked(@NonNull TorrentListItem item);

        void onItemPauseClicked(@NonNull TorrentListItem item);

        boolean isItemSelected(@NonNull TorrentListItem item);

        void onItemSelected(@NonNull TorrentListItem item, boolean selected);
    }

    public static final DiffUtil.ItemCallback<TorrentListItem> diffCallback = new DiffUtil.ItemCallback<>() {
        @Override
        public boolean areContentsTheSame(@NonNull TorrentListItem oldItem,
                                          @NonNull TorrentListItem newItem) {
            return oldItem.equalsContent(newItem);
        }

        @Override
        public boolean areItemsTheSame(@NonNull TorrentListItem oldItem,
                                       @NonNull TorrentListItem newItem) {
            return oldItem.equals(newItem);
        }

        @Override
        public Object getChangePayload(@NonNull TorrentListItem oldItem,
                                       @NonNull TorrentListItem newItem) {
            return PAYLOAD_INFO;
        }
    };
}
